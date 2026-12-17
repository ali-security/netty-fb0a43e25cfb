/*
 * Copyright 2026 The Netty Project
 *
 * The Netty Project licenses this file to you under the Apache License,
 * version 2.0 (the "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at:
 *
 *   https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations
 * under the License.
 */
package io.netty.handler.codec.spdy;

import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.TooLongFrameException;
import io.netty.handler.codec.http.FullHttpMessage;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

public class SpdyHttpDecoderTest {

    private static final int CLIENT_STREAM_ID = 1;

    private static SpdySynStreamFrame newSynStreamFrame(int streamId, boolean last) {
        SpdySynStreamFrame frame = new DefaultSpdySynStreamFrame(streamId, 0, (byte) 0);
        frame.setLast(last);
        SpdyHeaders headers = frame.headers();
        headers.set(SpdyHeaders.HttpNames.METHOD, "POST");
        headers.set(SpdyHeaders.HttpNames.PATH, "/upload");
        headers.set(SpdyHeaders.HttpNames.VERSION, "HTTP/1.1");
        headers.set(SpdyHeaders.HttpNames.HOST, "example.com");
        headers.set(SpdyHeaders.HttpNames.SCHEME, "https");
        return frame;
    }

    private static SpdySynReplyFrame newSynReplyFrame(int streamId, boolean last) {
        SpdySynReplyFrame frame = new DefaultSpdySynReplyFrame(streamId);
        frame.setLast(last);
        SpdyHeaders headers = frame.headers();
        headers.set(SpdyHeaders.HttpNames.STATUS, "200");
        headers.set(SpdyHeaders.HttpNames.VERSION, "HTTP/1.1");
        return frame;
    }

    @Test
    public void duplicateSynStreamReleasesPreviousMessage() {
        Map<Integer, FullHttpMessage> messageMap = new HashMap<Integer, FullHttpMessage>();
        EmbeddedChannel channel = new EmbeddedChannel(
                new SpdyHttpDecoder(SpdyVersion.SPDY_3_1, 1024, messageMap));

        assertFalse(channel.writeInbound(newSynStreamFrame(CLIENT_STREAM_ID, false)));
        FullHttpMessage first = messageMap.get(CLIENT_STREAM_ID);
        assertNotNull(first);
        assertEquals(1, first.refCnt());

        // A peer re-using the same stream-id must not leak the previously buffered message.
        assertFalse(channel.writeInbound(newSynStreamFrame(CLIENT_STREAM_ID, false)));
        FullHttpMessage second = messageMap.get(CLIENT_STREAM_ID);
        assertNotNull(second);
        assertNotSame(first, second);
        assertEquals(0, first.refCnt());

        assertFalse(channel.finish());
        assertEquals(0, second.refCnt());
    }

    @Test
    public void duplicateSynReplyReleasesPreviousMessage() {
        Map<Integer, FullHttpMessage> messageMap = new HashMap<Integer, FullHttpMessage>();
        EmbeddedChannel channel = new EmbeddedChannel(
                new SpdyHttpDecoder(SpdyVersion.SPDY_3_1, 1024, messageMap));

        assertFalse(channel.writeInbound(newSynReplyFrame(CLIENT_STREAM_ID, false)));
        FullHttpMessage first = messageMap.get(CLIENT_STREAM_ID);
        assertNotNull(first);
        assertEquals(1, first.refCnt());

        assertFalse(channel.writeInbound(newSynReplyFrame(CLIENT_STREAM_ID, false)));
        FullHttpMessage second = messageMap.get(CLIENT_STREAM_ID);
        assertNotNull(second);
        assertNotSame(first, second);
        assertEquals(0, first.refCnt());

        assertFalse(channel.finish());
        assertEquals(0, second.refCnt());
    }

    @Test
    public void rstStreamReleasesPendingMessage() {
        Map<Integer, FullHttpMessage> messageMap = new HashMap<Integer, FullHttpMessage>();
        EmbeddedChannel channel = new EmbeddedChannel(
                new SpdyHttpDecoder(SpdyVersion.SPDY_3_1, 1024, messageMap));

        assertFalse(channel.writeInbound(newSynStreamFrame(CLIENT_STREAM_ID, false)));
        FullHttpMessage pending = messageMap.get(CLIENT_STREAM_ID);
        assertNotNull(pending);

        assertFalse(channel.writeInbound(
                new DefaultSpdyRstStreamFrame(CLIENT_STREAM_ID, SpdyStreamStatus.CANCEL)));
        assertTrue(messageMap.isEmpty());
        assertEquals(0, pending.refCnt());

        assertFalse(channel.finish());
    }

    @Test
    public void tooLongContentReleasesPendingMessage() {
        Map<Integer, FullHttpMessage> messageMap = new HashMap<Integer, FullHttpMessage>();
        EmbeddedChannel channel = new EmbeddedChannel(
                new SpdyHttpDecoder(SpdyVersion.SPDY_3_1, 4, messageMap));

        assertFalse(channel.writeInbound(newSynStreamFrame(CLIENT_STREAM_ID, false)));
        FullHttpMessage pending = messageMap.get(CLIENT_STREAM_ID);
        assertNotNull(pending);

        try {
            channel.writeInbound(new DefaultSpdyDataFrame(CLIENT_STREAM_ID, Unpooled.wrappedBuffer(new byte[5])));
            fail("Expected TooLongFrameException");
        } catch (TooLongFrameException expected) {
            // expected
        }
        assertTrue(messageMap.isEmpty());
        assertEquals(0, pending.refCnt());

        assertFalse(channel.finish());
    }

    @Test
    public void handlerRemovedReleasesPendingMessages() {
        Map<Integer, FullHttpMessage> messageMap = new HashMap<Integer, FullHttpMessage>();
        SpdyHttpDecoder decoder = new SpdyHttpDecoder(SpdyVersion.SPDY_3_1, 1024, messageMap);
        EmbeddedChannel channel = new EmbeddedChannel(decoder);

        assertFalse(channel.writeInbound(newSynStreamFrame(CLIENT_STREAM_ID, false)));
        FullHttpMessage pending = messageMap.get(CLIENT_STREAM_ID);
        assertNotNull(pending);

        // Removing the decoder from a still-active channel must not leak buffered messages.
        channel.pipeline().remove(decoder);
        assertTrue(messageMap.isEmpty());
        assertEquals(0, pending.refCnt());

        assertFalse(channel.finish());
    }

    @Test
    public void channelInactiveReleasesPendingMessages() {
        Map<Integer, FullHttpMessage> messageMap = new HashMap<Integer, FullHttpMessage>();
        EmbeddedChannel channel = new EmbeddedChannel(
                new SpdyHttpDecoder(SpdyVersion.SPDY_3_1, 1024, messageMap));

        assertFalse(channel.writeInbound(newSynStreamFrame(CLIENT_STREAM_ID, false)));
        FullHttpMessage pending = messageMap.get(CLIENT_STREAM_ID);
        assertNotNull(pending);

        assertFalse(channel.finish());
        assertTrue(messageMap.isEmpty());
        assertEquals(0, pending.refCnt());
    }
}

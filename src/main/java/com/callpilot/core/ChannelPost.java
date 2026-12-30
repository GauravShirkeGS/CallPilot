package com.callpilot.core;

import java.time.Instant;

/**
 * One post recorded by reader/reader.py. eventId is the row in channel_post_event; replyTo is the Telegram message
 * this post answers, or null.
 */
public record ChannelPost(long eventId, long channelId, long messageId, Long replyTo, String kind, String text,
                          Instant postedAt) {
}

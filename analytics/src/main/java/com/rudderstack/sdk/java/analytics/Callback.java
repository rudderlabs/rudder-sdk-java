package com.rudderstack.sdk.java.analytics;


import com.rudderstack.sdk.java.analytics.messages.Message;

/**
 * Callback invoked when the client library is done processing a message.
 *
 * <p>Methods may be called on background threads, implementations must implement their own
 * synchronization if needed. Implementations should also take care to make the methods
 * non-blocking.
 */
public interface Callback {
    /**
     * Invoked when the message is successfully uploaded to Rudderstack.
     *
     * <p>Note: The Rudderstack HTTP API itself is asynchronous, so this doesn't indicate whether the
     * message was sent to all integrations or not — just that the message was sent to the Rudderstack API
     * and will be sent to integrations at a later time.
     */
    void success(Message message);

    /**
     * Called when flush releases its caller after a failed attempt and the client retains the
     * message. A later success or final failure follows. Do not resubmit the message.
     */
    default void retrying(Message message, DeliveryException failure) {}

    /**
     * Invoked when the library gives up on sending a message.
     *
     * <p>This could be due to exhausting retries, or other unexpected errors. Use the {@code
     * throwable} provided to take further action.
     */
    void failure(Message message, Throwable throwable);
}
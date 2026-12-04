package com.rudderstack.sdk.java.analytics.internal;

import com.rudderstack.sdk.java.analytics.messages.Message;
import java.util.Date;
import java.util.List;
import java.util.Map;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;

class FlushMessage implements Message {
    static final FlushMessage POISON = new FlushMessage();

    // The looper takes this snapshot after submitting all batches preceding a public flush.
    transient List<AnalyticsClient.BatchUploadTask> batches;

    FlushMessage() {}

    @Nonnull
    @Override
    public Type type() {
        throw new UnsupportedOperationException();
    }

    @Nonnull
    @Override
    public String messageId() {
        throw new UnsupportedOperationException();
    }

    @Nullable
    @Override
    public Date sentAt() {
        throw new UnsupportedOperationException();
    }

    @Nonnull
    @Override
    public String channel() {
        throw new UnsupportedOperationException();
    }

    @Nonnull
    @Override
    public Date timestamp() {
        throw new UnsupportedOperationException();
    }

    @Nullable
    @Override
    public Map<String, ?> context() {
        throw new UnsupportedOperationException();
    }

    @Nullable
    @Override
    public String anonymousId() {
        throw new UnsupportedOperationException();
    }

    @Nullable
    @Override
    public String userId() {
        throw new UnsupportedOperationException();
    }

    @Nullable
    @Override
    public Map<String, Object> integrations() {
        throw new UnsupportedOperationException();
    }

    @Override
    public String toString() {
        return "FlushMessage{}";
    }
}

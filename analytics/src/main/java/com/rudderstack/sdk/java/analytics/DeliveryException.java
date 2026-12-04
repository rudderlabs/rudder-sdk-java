package com.rudderstack.sdk.java.analytics;

import java.io.IOException;

/** The disposition and cumulative delivery diagnostics for a failed upload. */
public class DeliveryException extends IOException {
  public enum Kind {
    RETRYING,
    RETRY_EXHAUSTED,
    TERMINAL
  }

  private final Kind kind;
  private final String retryReason;
  private final int attempts;
  private final long elapsedMillis;

  public DeliveryException(
      String message,
      Throwable cause,
      Kind kind,
      String retryReason,
      int attempts,
      long elapsedMillis) {
    super(message, cause);
    this.kind = kind;
    this.retryReason = retryReason;
    this.attempts = attempts;
    this.elapsedMillis = elapsedMillis;
  }

  public Kind getKind() {
    return kind;
  }

  public boolean isFinal() {
    return kind != Kind.RETRYING;
  }

  public String getRetryReason() {
    return retryReason;
  }

  public int getAttempts() {
    return attempts;
  }

  public long getElapsedMillis() {
    return elapsedMillis;
  }
}

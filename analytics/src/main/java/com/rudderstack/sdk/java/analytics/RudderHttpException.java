package com.rudderstack.sdk.java.analytics;

import java.io.IOException;

/**
 * Exception passed to {@link Callback#failure} when an HTTP upload fails with a non-2xx response.
 */
public class RudderHttpException extends IOException {
  private final int statusCode;
  private final String statusText;
  private final String reason;

  public RudderHttpException(int statusCode, String statusText, String reason) {
    this(statusCode, statusText, reason, null);
  }

  public RudderHttpException(
      int statusCode, String statusText, String reason, String summaryPrefix) {
    super(formatMessage(statusCode, statusText, reason, summaryPrefix));
    this.statusCode = statusCode;
    this.statusText = statusText != null ? statusText : "";
    this.reason = reason != null ? reason : "";
  }

  public int getStatusCode() {
    return statusCode;
  }

  public String getStatusText() {
    return statusText;
  }

  public String getReason() {
    return reason;
  }

  private static String formatMessage(
      int statusCode, String statusText, String reason, String summaryPrefix) {
    StringBuilder builder = new StringBuilder();
    if (summaryPrefix != null && !summaryPrefix.trim().isEmpty()) {
      builder.append(summaryPrefix.trim()).append(": ");
    }
    builder.append("HTTP ").append(statusCode);
    if (statusText != null && !statusText.trim().isEmpty()) {
      builder.append(' ').append(statusText.trim());
    }
    if (reason != null && !reason.trim().isEmpty()) {
      builder.append(": ").append(reason.trim());
    }
    return builder.toString();
  }
}

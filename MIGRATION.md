# Migrating to v4

## Data plane URL is now required

In v3, omitting `setDataPlaneUrl(...)` (or `setUploadURL(...)`) silently sent events to `https://hosted.rudderlabs.com`.

In v4:

- The default `https://hosted.rudderlabs.com` endpoint is removed.
- Calling `RudderAnalytics.builder(writeKey).build()` without configuring `setDataPlaneUrl(String)` (or `setUploadURL(String)`) throws `IllegalStateException`.
- Passing a malformed URL to `setDataPlaneUrl(String)`, `endpoint(String)`, or `setUploadURL(String)` throws `IllegalArgumentException` at setup time instead of falling back to a default URL.

### Before (v3)

```java
RudderAnalytics analytics = RudderAnalytics
    .builder("<WRITE_KEY>")
    .build();
```

### After (v4)

```java
RudderAnalytics analytics = RudderAnalytics
    .builder("<WRITE_KEY>")
    .setDataPlaneUrl("<DATA_PLANE_URL>")
    .build();
```

If you provide a custom full batch endpoint URL, continue using `setUploadURL(String)`:

```java
RudderAnalytics analytics = RudderAnalytics
    .builder("<WRITE_KEY>")
    .setUploadURL("https://your-dataplane-url.example/v1/batch")
    .build();
```

## Failed send reporting and retry behavior

- Failed HTTP uploads now pass a `RudderHttpException` (a subclass of `IOException`) to `Callback.failure(Message, Throwable)`.
- `RudderHttpException` exposes `getStatusCode()`, `getStatusText()`, and `getReason()` (extracted from the server response body when available), both for non-retryable responses (such as `401 Unauthorized`) and when retries are exhausted on `429` or `5xx` responses.
- Exhausted transport retries pass an `IOException` whose cause is the underlying transport `IOException`.
- Default retry backoff and per-batch retry duration are bounded under one minute (`1s` base, `15s` cap, `45s` retry cycle budget). `analytics.flush()` remains non-blocking and triggers upload on the background executor.

```java
import com.rudderstack.sdk.java.analytics.Callback;
import com.rudderstack.sdk.java.analytics.RudderAnalytics;
import com.rudderstack.sdk.java.analytics.RudderHttpException;
import com.rudderstack.sdk.java.analytics.messages.Message;

RudderAnalytics analytics = RudderAnalytics
    .builder("<WRITE_KEY>")
    .setDataPlaneUrl("<DATA_PLANE_URL>")
    .callback(new Callback() {
      @Override
      public void success(Message message) {
        // Delivery succeeded.
      }

      @Override
      public void failure(Message message, Throwable throwable) {
        if (throwable instanceof RudderHttpException) {
          RudderHttpException httpError = (RudderHttpException) throwable;
          System.err.printf(
              "Delivery failed: %d %s (%s)%n",
              httpError.getStatusCode(),
              httpError.getStatusText(),
              httpError.getReason());
        } else {
          System.err.println("Delivery failed: " + throwable.getMessage());
        }
      }
    })
    .build();
```

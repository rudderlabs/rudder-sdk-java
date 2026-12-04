package com.rudderstack.sdk.java.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;

public class RudderAnalyticsBuilderTest {
  RudderAnalytics.Builder builder;

  @Before
  public void setUp() {
    builder = RudderAnalytics.builder("foo").setDataPlaneUrl("https://dataplane.example.com");
  }

  @Test
  public void nullWriteKey() {
    try {
      builder = RudderAnalytics.builder(null);
      fail("Should fail for null writeKey");
    } catch (NullPointerException e) {
      assertThat(e).hasMessage("writeKey cannot be null or empty.");
    }
  }

  @Test
  public void emptyWriteKey() {
    try {
      builder = RudderAnalytics.builder("");
      fail("Should fail for empty writeKey");
    } catch (NullPointerException e) {
      assertThat(e).hasMessage("writeKey cannot be null or empty.");
    }

    try {
      builder = RudderAnalytics.builder("  ");
      fail("Should fail for empty writeKey");
    } catch (NullPointerException e) {
      assertThat(e).hasMessage("writeKey cannot be null or empty.");
    }
  }

  @Test
  public void nullUserAgent() {
    try {
      builder.userAgent(null);
      fail("Should fail for null userAgent");
    } catch (NullPointerException e) {
      assertThat(e).hasMessage("userAgent cannot be null or empty.");
    }
  }

  @Test
  public void emptyUserAgent() {
    try {
      builder.userAgent("");
      fail("Should fail for empty userAgent");
    } catch (NullPointerException e) {
      assertThat(e).hasMessage("userAgent cannot be null or empty.");
    }

    try {
      builder.userAgent("  ");
      fail("Should fail for empty userAgent");
    } catch (NullPointerException e) {
      assertThat(e).hasMessage("userAgent cannot be null or empty.");
    }
  }

  @Test
  public void nullClient() {
    try {
      builder.client(null);
      fail("Should fail for null client");
    } catch (NullPointerException e) {
      assertThat(e).hasMessage("Null client");
    }
  }

  @Test
  public void nullLog() {
    try {
      builder.log(null);
      fail("Should fail for null log");
    } catch (NullPointerException e) {
      assertThat(e).hasMessage("Null log");
    }
  }

  @Test
  public void invalidRetryCount() {
    try {
      builder.retries(0);
      fail("Should fail for retries less than 1");
    } catch (IllegalArgumentException e) {
      assertThat(e).hasMessage("retries must be at least 1");
    }

    try {
      builder.retries(-1);
      fail("Should fail for retries less than 1");
    } catch (IllegalArgumentException e) {
      assertThat(e).hasMessage("retries must be at least 1");
    }
  }

  @Test
  public void nullTransformer() {
    try {
      builder.messageTransformer(null);
      fail("Should fail for null transformer");
    } catch (NullPointerException e) {
      assertThat(e).hasMessage("Null transformer");
    }
  }

  @Test
  public void duplicateTransformer() {
    MessageTransformer transformer = mock(MessageTransformer.class);
    try {
      builder.messageTransformer(transformer).messageTransformer(transformer);
      fail("Should fail for duplicate transformer");
    } catch (IllegalStateException e) {
      assertThat(e).hasMessage("MessageTransformer is already registered.");
    }
  }

  @Test
  public void buildsWithValidTransformer() {
    RudderAnalytics analytics = builder.messageTransformer(mock(MessageTransformer.class)).build();
    assertThat(analytics).isNotNull();
  }

  @Test
  public void nullInterceptor() {
    try {
      builder.messageInterceptor(null);
      fail("Should fail for null interceptor");
    } catch (NullPointerException e) {
      assertThat(e).hasMessage("Null interceptor");
    }
  }

  @Test
  public void duplicateInterceptor() {
    MessageInterceptor interceptor = mock(MessageInterceptor.class);
    try {
      builder.messageInterceptor(interceptor).messageInterceptor(interceptor);
      fail("Should fail for duplicate interceptor");
    } catch (IllegalStateException e) {
      assertThat(e).hasMessage("MessageInterceptor is already registered.");
    }
  }

  @Test
  public void buildsWithValidInterceptor() {
    RudderAnalytics analytics = builder.messageInterceptor(mock(MessageInterceptor.class)).build();
    assertThat(analytics).isNotNull();
  }

  @Test
  public void invalidFlushQueueSize() {
    try {
      builder.flushQueueSize(0);
      fail("Should fail for non positive flushQueueSize");
    } catch (IllegalArgumentException e) {
      assertThat(e).hasMessage("flushQueueSize must not be less than 1.");
    }

    try {
      builder.flushQueueSize(-1);
      fail("Should fail for non positive flushQueueSize");
    } catch (IllegalArgumentException e) {
      assertThat(e).hasMessage("flushQueueSize must not be less than 1.");
    }
  }

  @Test
  public void buildsWithValidFlushQueueSize() {
    RudderAnalytics analytics = builder.flushQueueSize(1).build();
    assertThat(analytics).isNotNull();
  }

  @Test
  public void invalidFlushInterval() {
    try {
      builder.flushInterval(-1, TimeUnit.SECONDS);
      fail("Should fail for negative flushInterval");
    } catch (IllegalArgumentException e) {
      assertThat(e).hasMessage("flushInterval must not be less than 1 second.");
    }

    try {
      builder.flushInterval(500, TimeUnit.MILLISECONDS);
      fail("Should fail for flushInterval < 1 second");
    } catch (IllegalArgumentException e) {
      assertThat(e).hasMessage("flushInterval must not be less than 1 second.");
    }

    // Exercise a bug where we only checked the number passed without converting to milliseconds
    try {
      builder.flushInterval(2000, TimeUnit.NANOSECONDS);
      fail("Should fail for flushInterval < 1 second");
    } catch (IllegalArgumentException e) {
      assertThat(e).hasMessage("flushInterval must not be less than 1 second.");
    }
  }

  @Test
  public void buildsWithValidFlushInterval() {
    RudderAnalytics analytics = builder.flushInterval(2, TimeUnit.SECONDS).build();
    assertThat(analytics).isNotNull();
  }

  @Test
  public void nullNetworkExecutor() {
    try {
      builder.networkExecutor(null);
      fail("Should fail for null network executor");
    } catch (NullPointerException e) {
      assertThat(e).hasMessage("Null networkExecutor");
    }
  }

  @Test
  public void buildsWithValidNetworkExecutor() {
    RudderAnalytics analytics = builder.networkExecutor(mock(ExecutorService.class)).build();
    assertThat(analytics).isNotNull();
  }

  @Test
  public void nullEndpoint() {
    try {
      builder.endpoint(null);
      fail("Should fail for null endpoint");
    } catch (NullPointerException e) {
      assertThat(e).hasMessage("dataPlaneUrl cannot be null.");
    }
  }

  @Test
  public void emptyEndpoint() {
    try {
      builder.endpoint("");
      fail("Should fail for empty endpoint");
    } catch (IllegalArgumentException e) {
      assertThat(e).hasMessageContaining("dataPlaneUrl");
    }

    try {
      builder.endpoint("  ");
      fail("Should fail for empty endpoint");
    } catch (IllegalArgumentException e) {
      assertThat(e).hasMessageContaining("dataPlaneUrl");
    }
  }

  @Test
  public void emptyDataPlaneUrl() {
    try {
      builder.setDataPlaneUrl("");
      fail("Should fail for empty dataPlaneUrl");
    } catch (IllegalArgumentException e) {
      assertThat(e).hasMessageContaining("dataPlaneUrl");
    }

    try {
      builder.setDataPlaneUrl("  ");
      fail("Should fail for empty dataPlaneUrl");
    } catch (IllegalArgumentException e) {
      assertThat(e).hasMessageContaining("dataPlaneUrl");
    }
  }

  @Test
  public void buildFailsWithoutDataPlaneUrlOrUploadURL() {
    try {
      RudderAnalytics.builder("foo").build();
      fail("Should fail when neither dataPlaneUrl nor uploadURL is configured");
    } catch (IllegalStateException e) {
      assertThat(e).hasMessageContaining("dataPlaneUrl");
    }
  }

  @Test
  public void invalidDataPlaneUrl() {
    for (String invalid : new String[] {"not-a-url", "https://", "ftp://dataplane.example.com",
        "https://dp.example.com/p?x=1", "https://dp.example.com/p#section",
        "https://dp.example.com/p?", "https://dp.example.com/p#"}) {
      try {
        RudderAnalytics.builder("foo").setDataPlaneUrl(invalid);
        fail("Should fail for invalid dataPlaneUrl: " + invalid);
      } catch (IllegalArgumentException e) {
        assertThat(e).hasMessageContaining("dataPlaneUrl");
      }
    }
  }

  @Test
  public void invalidUploadURL() {
    for (String invalid : new String[] {"not-a-url", "https://", "ftp://dataplane.example.com/v1/batch"}) {
      try {
        RudderAnalytics.builder("foo").setUploadURL(invalid);
        fail("Should fail for invalid uploadURL: " + invalid);
      } catch (IllegalArgumentException e) {
        assertThat(e).hasMessageContaining("uploadURL");
      }
    }
  }

  @Test
  public void buildsWithValidEndpoint() {
    RudderAnalytics analytics =
        RudderAnalytics.builder("foo").endpoint("https://dataplane.example.com").build();
    assertThat(analytics).isNotNull();
  }

  @Test
  public void buildsWithValidDataPlaneUrl() {
    RudderAnalytics analytics =
        RudderAnalytics.builder("foo").setDataPlaneUrl("https://dataplane.example.com").build();
    assertThat(analytics).isNotNull();
  }

  @Test
  public void buildsCorrectEndpoint() {
    RudderAnalytics.Builder fresh = RudderAnalytics.builder("foo");
    fresh.endpoint("https://dataplane.example.com");
    String expectedURL = "https://dataplane.example.com/v1/batch";
    assertEquals(expectedURL, fresh.endpoint.toString());
  }

  @Test
  public void buildsCorrectDataPlaneUrl() {
    RudderAnalytics.Builder fresh = RudderAnalytics.builder("foo");
    fresh.setDataPlaneUrl("https://dataplane.example.com");
    assertEquals("https://dataplane.example.com/v1/batch", fresh.endpoint.toString());

    fresh.setDataPlaneUrl("https://dataplane.example.com/");
    assertEquals("https://dataplane.example.com/v1/batch", fresh.endpoint.toString());

    fresh.setDataPlaneUrl("https://dataplane.example.com/sub");
    assertEquals("https://dataplane.example.com/sub/v1/batch", fresh.endpoint.toString());

    fresh.setDataPlaneUrl("https://dataplane.example.com/sub/");
    assertEquals("https://dataplane.example.com/sub/v1/batch", fresh.endpoint.toString());
  }

  @Test
  public void buildsWithValidUploadURL() {
    RudderAnalytics analytics =
        RudderAnalytics.builder("foo").setUploadURL("https://example.com/v2/batch/").build();
    assertThat(analytics).isNotNull();
  }

  @Test
  public void buildsCorrectEndpointWithUploadURL() {
    RudderAnalytics.Builder fresh = RudderAnalytics.builder("foo");
    fresh.setUploadURL("https://dummy.url/api/v1/rudderstack/").build();
    String expectedURL = "https://dummy.url/api/v1/rudderstack/";
    assertEquals(expectedURL, fresh.endpoint.toString());
  }

  @Test
  public void shouldPrioritizeDataPlaneUrlOverUploadURLWhenBothAreValid() throws Exception {
    java.util.concurrent.atomic.AtomicReference<String> requestedUrl =
        new java.util.concurrent.atomic.AtomicReference<>();
    java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
    okhttp3.OkHttpClient capturingClient =
        new okhttp3.OkHttpClient.Builder()
            .addInterceptor(
                chain -> {
                  requestedUrl.set(chain.request().url().toString());
                  latch.countDown();
                  return new okhttp3.Response.Builder()
                      .request(chain.request())
                      .protocol(okhttp3.Protocol.HTTP_1_1)
                      .code(200)
                      .message("OK")
                      .body(okhttp3.ResponseBody.create(null, "{}"))
                      .build();
                })
            .build();

    RudderAnalytics.Builder fresh = RudderAnalytics.builder("foo");
    RudderAnalytics analytics =
        fresh
            .setDataPlaneUrl("https://dataplane.example.com/prefix")
            .setUploadURL("https://dummy.url/api/v1/rudderstack/")
            .client(capturingClient)
            .flushQueueSize(1)
            .build();
    try {
      String expectedURL = "https://dataplane.example.com/prefix/v1/batch";
      assertEquals(expectedURL, fresh.endpoint.toString());
      assertEquals("https://dummy.url/api/v1/rudderstack/", fresh.uploadURL.toString());

      analytics.enqueue(
          com.rudderstack.sdk.java.analytics.messages.TrackMessage.builder("test").userId("u1"));
      analytics.flush();
      assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
      assertEquals(expectedURL, requestedUrl.get());
    } finally {
      analytics.shutdown();
    }
  }

  @Test
  public void buildsCorrectURLWithUploadURL() {
    RudderAnalytics.Builder fresh = RudderAnalytics.builder("foo");
    fresh.setUploadURL("https://example.com/v2/batch/").build();
    String expectedURL = "https://example.com/v2/batch/";
    assertEquals(expectedURL, fresh.uploadURL.toString());
  }

  @Test
  public void nullHostAndPrefixEndpoint() {
    try {
      builder.setUploadURL(null);
      fail("Should fail for null endpoint");
    } catch (NullPointerException e) {
      assertThat(e).hasMessage("Upload URL cannot be null or empty.");
    }
  }

  @Test
  public void emptyHostAndPrefixEndpoint() {
    try {
      builder.setUploadURL("");
      fail("Should fail for empty endpoint");
    } catch (NullPointerException e) {
      assertThat(e).hasMessage("Upload URL cannot be null or empty.");
    }

    try {
      builder.setUploadURL("  ");
      fail("Should fail for empty endpoint");
    } catch (NullPointerException e) {
      assertThat(e).hasMessage("Upload URL cannot be null or empty.");
    }
  }

  @Test
  public void nullThreadFactory() {
    try {
      builder.threadFactory(null);
      fail("Should fail for null thread factory");
    } catch (NullPointerException e) {
      assertThat(e).hasMessage("Null threadFactory");
    }
  }

  @Test
  public void buildsWithThreadFactory() {
    RudderAnalytics analytics = builder.threadFactory(mock(ThreadFactory.class)).build();
    assertThat(analytics).isNotNull();
  }

  @Test
  public void nullCallback() {
    try {
      builder.callback(null);
      fail("Should fail for null callback");
    } catch (NullPointerException e) {
      assertThat(e).hasMessage("Null callback");
    }
  }

  @Test
  public void duplicateCallback() {
    Callback callback = mock(Callback.class);
    try {
      builder.callback(callback).callback(callback);
    } catch (IllegalStateException e) {
      assertThat(e).hasMessage("Callback is already registered.");
    }
  }

  @Test
  public void buildsWithValidCallback() {
    RudderAnalytics analytics = builder.callback(mock(Callback.class)).build();
    assertThat(analytics).isNotNull();
  }

  @Test
  public void buildsWithForceTlsV1() {
    RudderAnalytics rudderAnalytics = builder.forceTlsVersion1().build();
    assertThat(rudderAnalytics).isNotNull();
  }

  @Test
  public void multipleCallbacks() {
    RudderAnalytics analytics =
        builder.callback(mock(Callback.class)).callback(mock(Callback.class)).build();

    assertThat(analytics).isNotNull();
  }

  @Test
  public void nullPlugin() {
    try {
      builder.plugin(null);
      fail("Should fail for null plugin");
    } catch (NullPointerException e) {
      assertThat(e).hasMessage("Null plugin");
    }
  }

  @Test
  public void pluginCanConfigure() {
    Plugin plugin = Mockito.mock(Plugin.class);
    builder.plugin(plugin);
    verify(plugin).configure(builder);
  }

  @Test
  public void invalidQueueCapacity() {
    try {
      builder.queueCapacity(0);
      fail("Should fail when queue capacity is 0");
    } catch (IllegalArgumentException e) {
      assertThat(e).hasMessage("capacity should be positive.");
    }

    try {
      builder.queueCapacity(-1);
      fail("Should fail when queue capacity is -1");
    } catch (IllegalArgumentException e) {
      assertThat(e).hasMessage("capacity should be positive.");
    }
  }

  @Test
  public void buildWithQueueCapacity() {
    RudderAnalytics analytics = builder.queueCapacity(10).build();
    assertThat(analytics).isNotNull();
  }
}

/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.apache.iotdb.metricscrape;

import org.apache.iotdb.metricscrape.MetricScrapeConfig.GlobalConfig;
import org.apache.iotdb.metricscrape.MetricScrapeConfig.ScrapeConfig;
import org.apache.iotdb.metricscrape.MetricScrapeConfig.StaticConfig;

import org.junit.Test;

import java.io.IOException;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class MetricScrapeServiceTest {

  @Test
  public void recoversOnNextScrapeAfterWriteFailure() throws Exception {
    FakeTableSession session = new FakeTableSession();
    session.failNextInserts(1);
    CountDownLatch success = new CountDownLatch(1);
    session.successfulInsertLatch = success;
    MetricScrapeService service =
        createService(
            config(Duration.ofMillis(50), List.of("target-a:9090")),
            new StubHttpClient(url -> "write_metric 1 1000\n"),
            session);

    try {
      service.start();
      assertTrue(
          "next scrape should retry after a write failure", success.await(5, TimeUnit.SECONDS));
      assertTrue(session.insertAttempts.get() >= 2);
      assertFalse(session.tablets.isEmpty());
    } finally {
      service.stop();
    }
  }

  @Test
  public void recoversOnNextScrapeAfterScrapeFailure() throws Exception {
    FakeTableSession session = new FakeTableSession();
    CountDownLatch success = new CountDownLatch(1);
    session.successfulInsertLatch = success;
    AtomicInteger calls = new AtomicInteger();
    MetricScrapeHttpClient client =
        new MetricScrapeHttpClient() {
          @Override
          public String get(String url, int timeoutMs) throws IOException {
            if (calls.getAndIncrement() == 0) {
              throw new IOException("simulated scrape failure");
            }
            return "scrape_metric 1 1000\n";
          }
        };
    MetricScrapeService service =
        createService(config(Duration.ofMillis(50), List.of("target-a:9090")), client, session);

    try {
      service.start();
      assertTrue(
          "next scrape should retry after a scrape failure", success.await(5, TimeUnit.SECONDS));
      assertTrue(calls.get() >= 2);
      assertFalse(session.tablets.isEmpty());
    } finally {
      service.stop();
    }
  }

  @Test
  public void scrapesAllStaticTargets() throws Exception {
    FakeTableSession session = new FakeTableSession();
    CountDownLatch success = new CountDownLatch(2);
    session.successfulInsertLatch = success;
    MetricScrapeService service =
        createService(
            config(Duration.ofHours(1), List.of("target-a:9090", "target-b:9090")),
            new StubHttpClient(
                url -> url.contains("target-a") ? "metric_a 1 1000\n" : "metric_b 2 1000\n"),
            session);

    try {
      service.start();
      assertTrue("both targets should be scraped", success.await(5, TimeUnit.SECONDS));
      service.stop();
      Set<String> tables = new HashSet<>();
      session.tablets.forEach(tablet -> tables.add(tablet.getTableName()));
      assertEquals(Set.of("metric_a", "metric_b"), tables);
    } finally {
      service.stop();
    }
  }

  @Test
  public void stopWaitsForInFlightScrapeBeforeClosingWriter() throws Exception {
    FakeTableSession session = new FakeTableSession();
    CountDownLatch getStarted = new CountDownLatch(1);
    CountDownLatch releaseGet = new CountDownLatch(1);
    MetricScrapeHttpClient client =
        new MetricScrapeHttpClient() {
          @Override
          public String get(String url, int timeoutMs) throws IOException {
            getStarted.countDown();
            try {
              releaseGet.await();
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
              throw new IOException("interrupted", e);
            }
            return "blocked_metric 1 1000\n";
          }
        };
    MetricScrapeService service =
        createService(config(Duration.ofHours(1), List.of("target-a:9090")), client, session);
    Thread stopper = null;

    try {
      service.start();
      assertTrue(getStarted.await(5, TimeUnit.SECONDS));
      stopper = new Thread(service::stop, "metric-scrape-stop-test");
      stopper.start();
      Thread.sleep(300);
      assertEquals(
          "session must stay open while a scrape is in flight", 0, session.closeCount.get());
      releaseGet.countDown();
      stopper.join(5000);
      assertFalse(stopper.isAlive());
      assertEquals(1, session.closeCount.get());
      assertEquals(1, session.successfulInserts.get());
    } finally {
      releaseGet.countDown();
      if (stopper != null && stopper.isAlive()) {
        stopper.join(5000);
      }
      service.stop();
    }
  }

  @Test(timeout = 15000)
  public void stopForcesShutdownWhenInFlightTaskExceedsTimeout() throws Exception {
    FakeTableSession session = new FakeTableSession();
    CountDownLatch getStarted = new CountDownLatch(1);
    CountDownLatch releaseGet = new CountDownLatch(1);
    CountDownLatch getFinished = new CountDownLatch(1);
    CountDownLatch interruptLatch = new CountDownLatch(1);
    MetricScrapeHttpClient client =
        new MetricScrapeHttpClient() {
          @Override
          public String get(String url, int timeoutMs) throws IOException {
            getStarted.countDown();
            while (true) {
              try {
                releaseGet.await();
                break;
              } catch (InterruptedException e) {
                interruptLatch.countDown();
              }
            }
            getFinished.countDown();
            return "blocked_metric 1 1000\n";
          }
        };
    MetricScrapeService service =
        createService(config(Duration.ofHours(1), List.of("target-a:9090")), client, session, 0);

    try {
      service.start();
      assertTrue(getStarted.await(5, TimeUnit.SECONDS));
      long startNanos = System.nanoTime();
      service.stop();
      long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

      assertTrue("stop should finish via the forced shutdown path", elapsedMillis < 10000);
      assertTrue(
          "shutdownNow should interrupt the in-flight task",
          interruptLatch.await(2, TimeUnit.SECONDS));
      assertEquals(1, session.closeCount.get());
      releaseGet.countDown();
      assertTrue(getFinished.await(5, TimeUnit.SECONDS));
    } finally {
      releaseGet.countDown();
      service.stop();
    }
  }

  private static MetricScrapeService createService(
      MetricScrapeConfig config, MetricScrapeHttpClient client, FakeTableSession session) {
    return createService(config, client, session, 30);
  }

  private static MetricScrapeService createService(
      MetricScrapeConfig config,
      MetricScrapeHttpClient client,
      FakeTableSession session,
      long shutdownTimeoutSeconds) {
    MetricTableWriter writer = new MetricTableWriter(config.getGlobal(), session);
    return new MetricScrapeService(
        config,
        client,
        new PrometheusTextParser(),
        new MetricScrapePlanner(),
        writer,
        shutdownTimeoutSeconds);
  }

  private static MetricScrapeConfig config(Duration interval, List<String> targets) {
    return new MetricScrapeConfig(
        new GlobalConfig(
            interval,
            Duration.ofSeconds(5),
            "test_db",
            "root",
            "root",
            List.of("127.0.0.1:6667"),
            1000),
        List.of(
            new ScrapeConfig(
                "cadvisor",
                "http",
                "/metrics",
                interval,
                Duration.ofSeconds(5),
                List.of(new StaticConfig(targets, Map.of())),
                List.of())));
  }

  private static final class StubHttpClient extends MetricScrapeHttpClient {
    private final Function<String, String> response;

    private StubHttpClient(Function<String, String> response) {
      this.response = response;
    }

    @Override
    public String get(String url, int timeoutMs) {
      return response.apply(url);
    }
  }
}

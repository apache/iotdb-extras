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

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class MetricScrapeHttpClientTest {

  @Test
  public void returnsBodyAndDisconnectsOnSuccess() throws Exception {
    FakeHttpURLConnection connection =
        new FakeHttpURLConnection(
            new URL("http://metrics.test/metrics"),
            200,
            new TrackingInputStream("metric 1\n"),
            null);
    MetricScrapeHttpClient client = new MetricScrapeHttpClient(url -> connection);

    assertEquals("metric 1\n", client.get("http://metrics.test/metrics", 1000));
    assertTrue(connection.disconnected);
  }

  @Test
  public void closesErrorStreamAndDisconnectsOnHttpError() throws Exception {
    for (int status : new int[] {401, 500}) {
      TrackingInputStream errorStream = new TrackingInputStream("error");
      FakeHttpURLConnection connection =
          new FakeHttpURLConnection(
              new URL("http://metrics.test/metrics"), status, null, errorStream);
      MetricScrapeHttpClient client = new MetricScrapeHttpClient(url -> connection);

      IOException error =
          assertThrows(IOException.class, () -> client.get("http://metrics.test/metrics", 1000));

      assertTrue(error.getMessage().contains("HTTP " + status));
      assertTrue(errorStream.closed);
      assertTrue(connection.disconnected);
    }
  }

  private static final class TrackingInputStream extends ByteArrayInputStream {
    private volatile boolean closed;

    private TrackingInputStream(String content) {
      super(content.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public void close() throws IOException {
      closed = true;
      super.close();
    }
  }

  private static final class FakeHttpURLConnection extends HttpURLConnection {
    private final int statusCode;
    private final InputStream inputStream;
    private final InputStream errorStream;
    private volatile boolean disconnected;

    private FakeHttpURLConnection(
        URL url, int statusCode, InputStream inputStream, InputStream errorStream) {
      super(url);
      this.statusCode = statusCode;
      this.inputStream = inputStream;
      this.errorStream = errorStream;
    }

    @Override
    public void disconnect() {
      disconnected = true;
    }

    @Override
    public boolean usingProxy() {
      return false;
    }

    @Override
    public void connect() {
      connected = true;
    }

    @Override
    public int getResponseCode() {
      return statusCode;
    }

    @Override
    public InputStream getInputStream() {
      return inputStream;
    }

    @Override
    public InputStream getErrorStream() {
      return errorStream;
    }

    @Override
    public OutputStream getOutputStream() {
      throw new UnsupportedOperationException("output stream is not used by tests");
    }
  }
}

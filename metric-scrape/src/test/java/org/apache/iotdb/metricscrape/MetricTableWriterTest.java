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

import org.apache.tsfile.enums.ColumnCategory;
import org.apache.tsfile.enums.TSDataType;
import org.apache.tsfile.write.record.Tablet;
import org.apache.tsfile.write.schema.IMeasurementSchema;
import org.junit.Test;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class MetricTableWriterTest {

  @Test
  public void writeMapsTableFieldTagsValuesAndTimestamps() throws Exception {
    FakeTableSession session = new FakeTableSession();
    MetricTableWriter writer = new MetricTableWriter(config(100), session);
    writer.initializeDatabase();

    Map<String, String> labels = Map.of("method", "query", "status", "ok");
    writer.write(
        List.of(
            sample("request_duration_seconds", "request_duration_seconds_count", labels, 3.0, 1000),
            sample(
                "request_duration_seconds", "request_duration_seconds_count", labels, 4.0, 2000)));

    assertEquals("CREATE DATABASE IF NOT EXISTS \"test_db\"", session.statements.get(0));
    assertEquals(1, session.tablets.size());
    Tablet tablet = session.tablets.get(0);
    assertEquals("request_duration_seconds", tablet.getTableName());
    assertEquals(
        List.of("method", "status", "request_duration_seconds_count"), columnNames(tablet));
    assertEquals(
        List.of(ColumnCategory.TAG, ColumnCategory.TAG, ColumnCategory.FIELD),
        tablet.getColumnTypes());
    assertEquals(
        List.of(TSDataType.STRING, TSDataType.STRING, TSDataType.DOUBLE),
        tablet.getSchemas().stream().map(IMeasurementSchema::getType).toList());
    assertEquals(2, tablet.getRowSize());
    assertEquals(1000L, tablet.getTimestamp(0));
    assertEquals(2000L, tablet.getTimestamp(1));
    assertEquals("query", tablet.getValue(0, 0).toString());
    assertEquals("ok", tablet.getValue(0, 1).toString());
    assertEquals(3.0, (Double) tablet.getValue(0, 2), 0.0);
    assertEquals(4.0, (Double) tablet.getValue(1, 2), 0.0);
  }

  @Test
  public void writeKeepsSummaryAndHistogramSamplesInOneTable() throws Exception {
    FakeTableSession session = new FakeTableSession();
    MetricTableWriter writer = new MetricTableWriter(config(100), session);

    writer.write(
        List.of(
            sample(
                "request_duration_seconds",
                "request_duration_seconds_sum",
                Map.of("method", "query"),
                10.5,
                1000),
            sample(
                "request_duration_seconds",
                "request_duration_seconds_count",
                Map.of("method", "query"),
                3.0,
                1000),
            sample(
                "request_duration_seconds",
                "request_duration_seconds_bucket",
                Map.of("method", "query", "le", "0.5"),
                2.0,
                1000)));

    assertEquals(3, session.tablets.size());
    Set<String> fields = new HashSet<>();
    for (Tablet tablet : session.tablets) {
      assertEquals("request_duration_seconds", tablet.getTableName());
      fields.add(
          tablet.getSchemas().stream()
              .map(IMeasurementSchema::getMeasurementName)
              .filter(name -> name.startsWith("request_duration_seconds_"))
              .findFirst()
              .orElseThrow());
      if (columnNames(tablet).contains("le")) {
        int leIndex = columnNames(tablet).indexOf("le");
        assertEquals("0.5", tablet.getValue(0, leIndex).toString());
      }
    }
    assertEquals(
        Set.of(
            "request_duration_seconds_sum",
            "request_duration_seconds_count",
            "request_duration_seconds_bucket"),
        fields);
  }

  @Test
  public void rejectsLabelCollisionAcrossSamplesBeforeInserting() {
    FakeTableSession session = new FakeTableSession();
    MetricTableWriter writer = new MetricTableWriter(config(100), session);

    IllegalArgumentException error =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                writer.write(
                    List.of(
                        sample("metric", "metric", Map.of("a-b", "1"), 1.0, 1000),
                        sample("metric", "metric", Map.of("a_b", "2"), 2.0, 1000))));

    assertTrue(error.getMessage().contains("a_b"));
    assertTrue(session.tablets.isEmpty());
  }

  @Test
  public void rejectsLabelAndFieldCollisionInOneTable() {
    FakeTableSession session = new FakeTableSession();
    MetricTableWriter writer = new MetricTableWriter(config(100), session);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            writer.write(
                List.of(sample("metric", "metric", Map.of("metric", "value"), 1.0, 1000))));
    assertTrue(session.tablets.isEmpty());
  }

  @Test
  public void rejectsTableNameCollisionAcrossMetricFamilies() {
    FakeTableSession session = new FakeTableSession();
    MetricTableWriter writer = new MetricTableWriter(config(100), session);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            writer.write(
                List.of(
                    sample("foo:bar", "foo:bar", Map.of(), 1.0, 1000),
                    sample("foo_bar", "foo_bar", Map.of(), 2.0, 1000))));
    assertTrue(session.tablets.isEmpty());
  }

  @Test
  public void rejectsFieldNameCollisionAcrossSamples() {
    FakeTableSession session = new FakeTableSession();
    MetricTableWriter writer = new MetricTableWriter(config(100), session);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            writer.write(
                List.of(
                    sample("metric", "m:a", Map.of(), 1.0, 1000),
                    sample("metric", "m_a", Map.of(), 2.0, 1000))));
    assertTrue(session.tablets.isEmpty());
  }

  @Test
  public void recoversAfterRejectedLabelFieldCollisionBatch() throws Exception {
    FakeTableSession session = new FakeTableSession();
    MetricTableWriter writer = new MetricTableWriter(config(100), session);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            writer.write(
                List.of(sample("metric", "metric", Map.of("metric", "value"), 1.0, 1000))));
    assertTrue(session.tablets.isEmpty());

    writer.write(List.of(sample("metric", "metric", Map.of(), 2.0, 2000)));

    assertEquals(1, session.tablets.size());
    Tablet tablet = session.tablets.get(0);
    assertEquals("metric", tablet.getTableName());
    assertEquals(List.of("metric"), columnNames(tablet));
    assertEquals(1, tablet.getRowSize());
    assertEquals(2.0, (Double) tablet.getValue(0, 0), 0.0);
  }

  @Test
  public void recoversAfterRejectedTableCollisionBatch() throws Exception {
    FakeTableSession session = new FakeTableSession();
    MetricTableWriter writer = new MetricTableWriter(config(100), session);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            writer.write(
                List.of(
                    sample("foo:bar", "foo:bar", Map.of(), 1.0, 1000),
                    sample("foo_bar", "foo_bar", Map.of(), 2.0, 1000))));
    assertTrue(session.tablets.isEmpty());

    writer.write(List.of(sample("foo_bar", "foo_bar", Map.of(), 3.0, 3000)));

    assertEquals(1, session.tablets.size());
    assertEquals("foo_bar", session.tablets.get(0).getTableName());
  }

  private static GlobalConfig config(int batchSize) {
    return new GlobalConfig(
        Duration.ofSeconds(15),
        Duration.ofSeconds(10),
        "test_db",
        "root",
        "root",
        List.of("127.0.0.1:6667"),
        batchSize);
  }

  private static PrometheusSample sample(
      String family, String metricName, Map<String, String> labels, double value, long timestamp) {
    return new PrometheusSample(family, metricName, labels, value, timestamp);
  }

  private static List<String> columnNames(Tablet tablet) {
    return tablet.getSchemas().stream().map(IMeasurementSchema::getMeasurementName).toList();
  }
}

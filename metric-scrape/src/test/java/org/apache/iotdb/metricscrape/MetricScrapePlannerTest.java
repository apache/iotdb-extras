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
import org.apache.iotdb.metricscrape.MetricScrapeConfig.RelabelConfig;
import org.apache.iotdb.metricscrape.MetricScrapeConfig.ScrapeConfig;
import org.apache.iotdb.metricscrape.MetricScrapeConfig.StaticConfig;

import org.junit.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;

public class MetricScrapePlannerTest {

  @Test
  public void buildsMultipleTargetsWithPerTargetLabels() {
    GlobalConfig global =
        new GlobalConfig(
            Duration.ofSeconds(15),
            Duration.ofSeconds(10),
            "test_db",
            "root",
            "root",
            List.of("127.0.0.1:6667"),
            1000);
    ScrapeConfig scrape =
        new ScrapeConfig(
            "cadvisor",
            "https",
            "/metrics",
            Duration.ofSeconds(30),
            Duration.ofSeconds(5),
            List.of(new StaticConfig(List.of("node1:8080", "node2:8080"), Map.of("env", "test"))),
            List.of(new RelabelConfig("cluster", "prod")));
    MetricScrapeConfig config = new MetricScrapeConfig(global, List.of(scrape));

    List<MetricScrapeTarget> targets = new MetricScrapePlanner().buildTargets(config);

    assertEquals(2, targets.size());
    assertEquals("https://node1:8080/metrics", targets.get(0).getUrl());
    assertEquals("https://node2:8080/metrics", targets.get(1).getUrl());
    assertEquals("cadvisor", targets.get(0).getLabels().get("job_name"));
    assertEquals("node1:8080", targets.get(0).getLabels().get("instance"));
    assertEquals("test", targets.get(0).getLabels().get("env"));
    assertEquals("prod", targets.get(0).getLabels().get("cluster"));
    assertEquals(Duration.ofSeconds(30), targets.get(0).getInterval());
    assertEquals(Duration.ofSeconds(5), targets.get(0).getTimeout());
  }
}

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

import org.apache.iotdb.isession.ITableSession;
import org.apache.iotdb.isession.SessionDataSet;
import org.apache.iotdb.rpc.IoTDBConnectionException;
import org.apache.iotdb.rpc.StatementExecutionException;

import org.apache.tsfile.write.record.Tablet;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

final class FakeTableSession implements ITableSession {

  final List<String> statements = new CopyOnWriteArrayList<>();
  final List<Tablet> tablets = new CopyOnWriteArrayList<>();
  final AtomicInteger insertAttempts = new AtomicInteger();
  final AtomicInteger successfulInserts = new AtomicInteger();
  final AtomicInteger closeCount = new AtomicInteger();
  final AtomicInteger failuresRemaining = new AtomicInteger();
  volatile CountDownLatch successfulInsertLatch;

  void failNextInserts(int count) {
    failuresRemaining.set(count);
  }

  @Override
  public void insert(Tablet tablet) throws IoTDBConnectionException, StatementExecutionException {
    insertAttempts.incrementAndGet();
    int remaining = failuresRemaining.get();
    if (remaining > 0 && failuresRemaining.compareAndSet(remaining, remaining - 1)) {
      throw new IoTDBConnectionException("simulated insert failure");
    }
    tablets.add(tablet);
    successfulInserts.incrementAndGet();
    CountDownLatch latch = successfulInsertLatch;
    if (latch != null) {
      latch.countDown();
    }
  }

  @Override
  public void executeNonQueryStatement(String sql)
      throws IoTDBConnectionException, StatementExecutionException {
    statements.add(sql);
  }

  @Override
  public SessionDataSet executeQueryStatement(String sql)
      throws StatementExecutionException, IoTDBConnectionException {
    throw new UnsupportedOperationException("executeQueryStatement is not used by tests");
  }

  @Override
  public SessionDataSet executeQueryStatement(String sql, long timeoutInMs)
      throws StatementExecutionException, IoTDBConnectionException {
    throw new UnsupportedOperationException("executeQueryStatement is not used by tests");
  }

  @Override
  public void close() {
    closeCount.incrementAndGet();
  }
}

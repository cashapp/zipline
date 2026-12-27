/*
 * Copyright (C) 2026 Square, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package app.cash.zipline

import app.cash.zipline.testing.newEndpointPair
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield

internal class LambdaTest {
  interface CallbackService : ZiplineService {
    fun setCallback(callback: (String) -> Unit)
    fun withService(block: (CallbackService) -> String): String
    fun withCounter(block: (Counter) -> String): String
    fun format(block: (String, Int, Boolean, Long) -> String): String
    suspend fun compute(block: suspend (Int) -> Int): Int
    suspend fun deferredCounter(): suspend () -> Int
    fun counter(): () -> Int
    fun combine(a: Int, b: Int, operation: ((Int, Int) -> Int)?): Int
  }

  interface Counter : ZiplineService {
    fun count(): Int
  }

  class RealCallbackService : CallbackService, ZiplineScoped {
    override val scope = ZiplineScope()
    lateinit var listener: (String) -> Unit

    override fun setCallback(callback: (String) -> Unit) {
      listener = callback
    }

    override fun withService(block: (CallbackService) -> String) = block(RealCallbackService())

    override fun withCounter(block: (Counter) -> String) = block(object : Counter {
      override fun count() = 42
    })

    override fun format(block: (String, Int, Boolean, Long) -> String) =
      block("value", 2, true, 9L)

    override suspend fun compute(block: suspend (Int) -> Int) = block(5)

    override suspend fun deferredCounter(): suspend () -> Int {
      yield()
      var count = 0
      return {
        yield()
        ++count
      }
    }

    override fun counter(): () -> Int {
      var count = 0
      return { ++count }
    }

    override fun combine(a: Int, b: Int, operation: ((Int, Int) -> Int)?) =
      operation?.invoke(a, b) ?: 0

    override fun close() = scope.close()
  }

  @Test
  fun callbackOutlivesCall() = runTest {
    val (a, b) = newEndpointPair(this)
    val service = RealCallbackService()
    a.bind<CallbackService>("service", service)
    val client = b.take<CallbackService>("service")
    val messages = mutableListOf<String>()
    client.setCallback { messages += it }
    service.listener("one")
    service.listener("two")
    assertEquals(listOf("one", "two"), messages)

    service.scope.close()
    assertEquals(emptySet(), b.serviceNames)
    assertFailsWith<IllegalStateException> { service.listener("three") }
    client.close()
  }

  @Test
  fun unscopedServiceOwnsItsCallbacks() = runTest {
    val (a, b) = newEndpointPair(this)
    val service = RealCallbackService()
    a.bind<CallbackService>("service", object : CallbackService by service {})
    val client = b.take<CallbackService>("service")
    var message = ""
    client.setCallback { message = it }
    service.listener("hello")
    assertEquals("hello", message)
    client.close()
    assertEquals(emptySet(), b.serviceNames)
  }

  @Test
  fun replacingACallbackDoesNotInvalidateRetainedReferences() = runTest {
    val (a, b) = newEndpointPair(this)
    val service = RealCallbackService()
    a.bind<CallbackService>("service", object : CallbackService by service {})
    val client = b.take<CallbackService>("service")
    val messages = mutableListOf<String>()
    client.setCallback { messages += "first $it" }
    val first = service.listener
    repeat(100) { i -> client.setCallback { messages += "$i $it" } }

    first("hello")
    service.listener("world")
    assertEquals(listOf("first hello", "99 world"), messages)
    client.close()
    assertEquals(emptySet(), b.serviceNames)
  }

  @Test
  fun returnedLambdaSharesTakeScope() = runTest {
    val (a, b) = newEndpointPair(this)
    a.bind<CallbackService>("service", RealCallbackService())
    val scope = ZiplineScope()
    val client = b.take<CallbackService>("service", scope)
    val counter = client.counter()
    assertEquals(1, counter())
    client.close()
    assertEquals(2, counter())

    scope.close()
    assertEquals(emptySet(), a.serviceNames)
  }

  @Test
  fun returnedLambdaWithoutExplicitScopeClosesWithService() = runTest {
    val (a, b) = newEndpointPair(this)
    a.bind<CallbackService>("service", RealCallbackService())
    val client = b.take<CallbackService>("service")
    val counter = client.counter()
    assertEquals(1, counter())
    client.close()
    assertEquals(emptySet(), a.serviceNames)
    assertFailsWith<IllegalStateException> { counter() }
  }

  @Test
  fun functionReturnedAfterOwnerClosesIsReleased() = runTest {
    val (a, b) = newEndpointPair(this)
    a.bind<CallbackService>("service", RealCallbackService())
    val client = b.take<CallbackService>("service")
    val pending = async(start = CoroutineStart.UNDISPATCHED) { client.deferredCounter() }
    client.close()

    testScheduler.advanceUntilIdle()
    assertTrue(pending.isCompleted)
    val counter = pending.await()
    assertFailsWith<IllegalStateException> { counter() }
    assertEquals(emptySet(), a.serviceNames)
    assertEquals(emptySet(), b.serviceNames)
  }

  @Test
  fun closingAliasReleasesOnlyFunctionsOwnedByTheService() = runTest {
    val (a, b) = newEndpointPair(this)
    a.bind<CallbackService>("service", RealCallbackService())
    val client = b.take<CallbackService>("service")
    val scope = ZiplineScope()
    val alias = client.withScope(scope)
    val owned = client.counter()
    val suspended = client.deferredCounter()
    val independent = alias.counter()

    alias.close()
    client.close()
    assertFailsWith<IllegalStateException> { owned() }
    assertFailsWith<IllegalStateException> { suspended() }
    assertEquals(1, independent())
    scope.close()
    assertEquals(emptySet(), a.serviceNames)
  }

  @Test
  fun callbackReceivesServiceByReference() = runTest {
    val (a, b) = newEndpointPair(this)
    a.bind<CallbackService>("service", RealCallbackService())
    val scope = ZiplineScope()
    val client = b.take<CallbackService>("service", scope)
    val result = client.withService { service ->
      service.use { it.combine(1, 2, null).toString() }
    }
    assertEquals("0", result)
    assertEquals("42", client.withCounter { counter -> counter.use { it.count().toString() } })
    scope.close()
    assertEquals(emptySet(), a.serviceNames)
    assertEquals(emptySet(), b.serviceNames)
  }

  @Test
  fun heterogeneousParameters() = runTest {
    val (a, b) = newEndpointPair(this)
    a.bind<CallbackService>("service", RealCallbackService())
    val client = b.take<CallbackService>("service")
    assertEquals("value 2 true 9", client.format { s, i, flag, l -> "$s $i $flag $l" })
    client.close()
    assertEquals(emptySet(), b.serviceNames)
  }

  @Test
  fun suspendingFunctionsWorkInBothDirections() = runTest {
    val (a, b) = newEndpointPair(this)
    a.bind<CallbackService>("service", RealCallbackService())
    val scope = ZiplineScope()
    val client = b.take<CallbackService>("service", scope)
    val doubled = client.compute {
      yield()
      it * 2
    }
    assertEquals(10, doubled)
    val counter = client.deferredCounter()
    assertEquals(1, counter())
    assertEquals(2, counter())
    scope.close()
    assertEquals(emptySet(), a.serviceNames)
    assertEquals(emptySet(), b.serviceNames)
  }

  @Test
  fun cancellationReachesCallback() = runTest {
    val (a, b) = newEndpointPair(this)
    a.bind<CallbackService>("service", RealCallbackService())
    val client = b.take<CallbackService>("service")
    val started = CompletableDeferred<Unit>()
    val finished = CompletableDeferred<Unit>()
    val call = async {
      client.compute {
        started.complete(Unit)
        try {
          awaitCancellation()
        } finally {
          finished.complete(Unit)
        }
      }
    }
    started.await()
    call.cancelAndJoin()
    finished.await()
    client.close()
    assertEquals(emptySet(), a.serviceNames)
    assertEquals(emptySet(), b.serviceNames)
  }

  @Test
  fun nullableBinaryOperation() = runTest {
    val (a, b) = newEndpointPair(this)
    a.bind<CallbackService>("service", RealCallbackService())
    val client = b.take<CallbackService>("service")
    assertEquals(0, client.combine(5, 3, null))
    val exception = assertFailsWith<ZiplineException> {
      client.combine(5, 3) { _, _ -> error("boom") }
    }
    assertContains(exception.toString(), "boom")
    assertEquals(2, client.combine(5, 3) { x, y -> x - y })
    client.close()
    assertEquals(emptySet(), b.serviceNames)
  }
}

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
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.Dispatchers.Unconfined
import kotlinx.coroutines.runBlocking

internal class LambdaTest {
  interface CallbackService : ZiplineService {
    fun setCallback(callback: (String) -> Unit)
    fun counter(): () -> Int
    fun combine(a: Int, b: Int, operation: ((Int, Int) -> Int)?): Int
  }

  class RealCallbackService : CallbackService, ZiplineScoped {
    override val scope = ZiplineScope()
    lateinit var listener: (String) -> Unit

    override fun setCallback(callback: (String) -> Unit) {
      listener = callback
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
  fun callbackOutlivesCall() = runBlocking(Unconfined) {
    val (a, b) = newEndpointPair(this)
    val service = RealCallbackService()
    a.bind<CallbackService>("service", service)
    val client = b.take<CallbackService>("service")
    val messages = mutableListOf<String>()
    client.setCallback { messages += it }
    service.listener("one")
    service.listener("two")
    assertEquals(listOf("one", "two"), messages)

    client.close()
    assertEquals(emptySet(), b.serviceNames)
    assertFailsWith<IllegalStateException> { service.listener("three") }
    Unit
  }

  @Test
  fun returnedLambdaSharesTakeScope() = runBlocking(Unconfined) {
    val (a, b) = newEndpointPair(this)
    a.bind<CallbackService>("service", RealCallbackService())
    val scope = ZiplineScope()
    val client = b.take<CallbackService>("service", scope)
    val counter = client.counter()
    assertEquals(1, counter())
    assertEquals(2, counter())

    scope.close()
    assertEquals(emptySet(), a.serviceNames)
  }

  @Test
  fun nullableBinaryOperation() = runBlocking(Unconfined) {
    val (a, b) = newEndpointPair(this)
    a.bind<CallbackService>("service", RealCallbackService())
    val client = b.take<CallbackService>("service")
    assertEquals(0, client.combine(5, 3, null))
    assertEquals(2, client.combine(5, 3) { x, y -> x - y })
    client.close()
    assertEquals(emptySet(), b.serviceNames)
  }
}

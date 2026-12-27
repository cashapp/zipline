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
package app.cash.zipline.internal.bridge

import app.cash.zipline.ZiplineService
import app.cash.zipline.ziplineServiceSerializer
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

internal fun interface LambdaService<A, R> : ZiplineService {
  fun invoke(args: A): R
}

internal fun interface SuspendingLambdaService<A, R> : ZiplineService {
  suspend fun invoke(args: A): R
}

@PublishedApi
internal fun <F> lambdaSerializer(
  serializers: List<KSerializer<*>>,
  invoke: (F, List<*>) -> Any?,
  wrap: ((List<*>) -> Any?) -> F,
): KSerializer<F> {
  return LambdaSerializer<F, LambdaService<List<*>, Any?>>(
    ziplineServiceSerializer(LambdaService::class, serviceSerializers(serializers)),
    { function -> LambdaService { args -> invoke(function, args) } },
    { wrap(it::invoke) },
  )
}

@PublishedApi
internal fun <F> suspendingLambdaSerializer(
  serializers: List<KSerializer<*>>,
  invoke: suspend (F, List<*>) -> Any?,
  wrap: (suspend (List<*>) -> Any?) -> F,
): KSerializer<F> {
  return LambdaSerializer<F, SuspendingLambdaService<List<*>, Any?>>(
    ziplineServiceSerializer(SuspendingLambdaService::class, serviceSerializers(serializers)),
    { function -> SuspendingLambdaService { args -> invoke(function, args) } },
    { wrap(it::invoke) },
  )
}

// The endpoint caches service types by serial name. Distinguish different argument lists even
// when their functions return the same type.
private fun serviceSerializers(serializers: List<KSerializer<*>>): List<KSerializer<*>> {
  val types = serializers.map {
    if (it is ZiplineServiceAdapter<*>) ServiceTypeSerializer(it) else it
  }
  val parameters = types.dropLast(1)
  val args = ArgsListSerializer(parameters, serialName("Args", parameters))
  return listOf(args, types.last())
}

// All service adapters use the same pass-by-reference descriptor. Keep the concrete type
// in the function signature so callbacks taking different services cannot share an adapter.
private data class ServiceTypeSerializer<T : ZiplineService>(
  private val adapter: ZiplineServiceAdapter<T>,
) : KSerializer<T> by adapter {
  override val descriptor = SerialDescriptor(adapter.serialName, adapter.descriptor)
}

private class LambdaSerializer<F, S : ZiplineService>(
  delegate: KSerializer<S>,
  private val toService: (F) -> S,
  private val toFunction: (S) -> F,
) : KSerializer<F> {
  private val adapter = delegate as ZiplineServiceAdapter<S>
  override val descriptor = SerialDescriptor(adapter.serialName, adapter.descriptor)

  override fun serialize(encoder: Encoder, value: F) {
    encoder.encodeSerializableValue(adapter, toService(value))
  }

  override fun deserialize(decoder: Decoder): F {
    return toFunction(adapter.deserialize(decoder, isCallback = true))
  }

  override fun equals(other: Any?) = other is LambdaSerializer<*, *> && other.adapter == adapter

  override fun hashCode() = adapter.hashCode()
}

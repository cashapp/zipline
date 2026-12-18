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
import kotlinx.serialization.modules.SerializersModule

internal fun interface LambdaService<A, R> : ZiplineService {
  fun invoke(args: A): R
}

internal fun interface SuspendingLambdaService<A, R> : ZiplineService {
  suspend fun invoke(args: A): R
}

@PublishedApi
internal fun <F> SerializersModule.lambdaSerializer(
  serializers: List<KSerializer<*>>,
  invoke: (F, List<*>) -> Any?,
  wrap: ((List<*>) -> Any?) -> F,
): KSerializer<F> {
  return LambdaSerializer<F, LambdaService<List<*>, Any?>>(
    endpoint(),
    ziplineServiceSerializer(LambdaService::class, serviceSerializers(serializers)),
    { function -> LambdaService { args -> invoke(function, args) } },
    { wrap(it::invoke) },
  )
}

@PublishedApi
internal fun <F> SerializersModule.suspendingLambdaSerializer(
  serializers: List<KSerializer<*>>,
  invoke: suspend (F, List<*>) -> Any?,
  wrap: (suspend (List<*>) -> Any?) -> F,
): KSerializer<F> {
  return LambdaSerializer<F, SuspendingLambdaService<List<*>, Any?>>(
    endpoint(),
    ziplineServiceSerializer(SuspendingLambdaService::class, serviceSerializers(serializers)),
    { function -> SuspendingLambdaService { args -> invoke(function, args) } },
    { wrap(it::invoke) },
  )
}

private fun SerializersModule.endpoint(): Endpoint {
  return (requireContextual<PassByReference>(PassByReference::class, emptyList())
    as PassByReferenceSerializer).endpoint
}

// The endpoint caches service types by serial name. Distinguish different argument lists even
// when their functions return the same type.
private fun serviceSerializers(serializers: List<KSerializer<*>>): List<KSerializer<*>> {
  val parameters = serializers.dropLast(1)
  val args = ArgsListSerializer(parameters)
  val arguments = object : KSerializer<List<*>> by args {
    override val descriptor = SerialDescriptor(serialName("Args", parameters), args.descriptor)
  }
  return listOf(arguments, serializers.last())
}

private class LambdaSerializer<F, S : ZiplineService>(
  private val endpoint: Endpoint,
  private val delegate: KSerializer<S>,
  private val toService: (F) -> S,
  private val toFunction: (S) -> F,
) : KSerializer<F> {
  override val descriptor = delegate.descriptor

  override fun serialize(encoder: Encoder, value: F) {
    encoder.encodeSerializableValue(delegate, toService(value))
  }

  override fun deserialize(decoder: Decoder): F {
    // A function has no close() method. Give unscoped arguments the receiver's lifetime.
    val receiver = endpoint.decodingService
    if (endpoint.takeScope == null && receiver != null) {
      return endpoint.withTakeScope(receiver.callbackScope()) {
        toFunction(decoder.decodeSerializableValue(delegate))
      }
    }
    return toFunction(decoder.decodeSerializableValue(delegate))
  }

  override fun equals(other: Any?) = other is LambdaSerializer<*, *> && other.delegate == delegate

  override fun hashCode() = delegate.hashCode()
}

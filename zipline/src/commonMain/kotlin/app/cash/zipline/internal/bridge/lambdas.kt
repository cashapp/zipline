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
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.modules.SerializersModuleBuilder

internal fun interface Lambda0<R> : ZiplineService {
  fun invoke(): R
}

internal fun interface Lambda1<A, R> : ZiplineService {
  fun invoke(a: A): R
}

internal fun interface Lambda2<A, B, R> : ZiplineService {
  fun invoke(a: A, b: B): R
}

internal fun SerializersModuleBuilder.lambdaSerializers(endpoint: Endpoint) {
  contextual(Function0::class) { serializers ->
    LambdaSerializer<() -> Any?, Lambda0<Any?>>(
      endpoint,
      ziplineServiceSerializer(Lambda0::class, serializers),
      { Lambda0(it) },
      { it::invoke },
    )
  }
  contextual(Function1::class) { serializers ->
    LambdaSerializer<(Any?) -> Any?, Lambda1<Any?, Any?>>(
      endpoint,
      ziplineServiceSerializer(Lambda1::class, serializers),
      { Lambda1(it) },
      { it::invoke },
    )
  }
  contextual(Function2::class) { serializers ->
    LambdaSerializer<(Any?, Any?) -> Any?, Lambda2<Any?, Any?, Any?>>(
      endpoint,
      ziplineServiceSerializer(Lambda2::class, serializers),
      { Lambda2(it) },
      { it::invoke },
    )
  }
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

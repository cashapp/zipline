/*
 * Copyright (C) 2021 Square, Inc.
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
package app.cash.zipline.testing

import app.cash.zipline.Zipline
import app.cash.zipline.asDynamicFunction
import app.cash.zipline.sourceType

class JsEchoService(
  private val greeting: String,
) : EchoService {
  override fun echo(request: EchoRequest): EchoResponse {
    return EchoResponse("$greeting from JavaScript, ${request.message}")
  }
}

private val zipline by lazy { Zipline.get() }

/**
 * Force the lazy zipline to be initialized. This is necessary for tests that connect to the host
 * platform without binding or taking any services.
 */
@JsExport
fun initZipline() {
  zipline.toString()
}

@JsExport
fun prepareJsBridges() {
  zipline.bind<EchoService>("helloService", JsEchoService("hello"))
  zipline.bind<EchoService>("yoService", JsEchoService("yo"))
}

@JsExport
fun prepareLambdaBridge() {
  zipline.bind<LambdaEchoService>("lambda", object : LambdaEchoService {
    override fun decorate(prefix: String, block: (String) -> String): (String) -> String {
      return { message -> prefix + block(message) }
    }

    override suspend fun echo(
      request: EchoRequest,
      block: suspend (EchoRequest) -> EchoResponse,
    ) = block(request)
  })
}

@JsExport
fun callSupService(message: String): String {
  val supService = zipline.take<EchoService>("supService")
  val echoResponse = supService.echo(EchoRequest(message))
  return "JavaScript received '${echoResponse.message}' from the JVM"
}

@JsExport
fun callSupServiceDynamically(message: String): String {
  val supService = zipline.take<EchoService>("supService")
  val echoFunction = supService.sourceType!!.functions.single { "echo" in it.signature }
    .asDynamicFunction()
  val echoResponse = echoFunction(supService, arrayOf(js("""{"message":message}""")))
  return "JavaScript received '${echoResponse.asDynamic().message}' dynamically"
}

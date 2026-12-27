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

package app.cash.zipline.kotlin

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.builders.IrBuilderWithScope
import org.jetbrains.kotlin.ir.builders.declarations.addValueParameter
import org.jetbrains.kotlin.ir.builders.declarations.buildFun
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irInt
import org.jetbrains.kotlin.ir.builders.irReturn
import org.jetbrains.kotlin.ir.builders.irVararg
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrDeclarationParent
import org.jetbrains.kotlin.ir.declarations.IrValueParameter
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.expressions.impl.IrFunctionExpressionImpl
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.starProjectedType
import org.jetbrains.kotlin.ir.types.typeWith
import org.jetbrains.kotlin.ir.util.functions
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.SpecialNames

/**
 * Adapts a Kotlin function to the bridge's argument list in both directions. For example,
 * a binary function needs `{ f, args -> f(args[0], args[1]) }` to call the original function and
 * `{ call -> { a, b -> call(listOf(a, b)) } }` to invoke it remotely.
 */
internal class LambdaAdapterGenerator(
  private val context: IrPluginContext,
  private val apis: ZiplineApis,
  private val arity: Int,
  private val suspending: Boolean,
) {
  private val builtIns = context.irBuiltIns
  private val any = builtIns.anyNType
  private val list = builtIns.listClass.typeWith(any)
  private val parameters = List(arity) { any }
  private val functionType = function(arity).typeWith(parameters + any)
  private val callType = function(1).typeWith(list, any)

  private fun function(n: Int) = when {
    suspending -> builtIns.suspendFunctionN(n)
    else -> builtIns.functionN(n)
  }

  fun generate(serializers: IrExpression, builder: IrBuilderWithScope): IrExpression =
    with(builder) {
      val factory = apis.lambdaSerializer(suspending)
      irCall(factory, apis.kSerializer.starProjectedType).apply {
        typeArguments[0] = functionType
        arguments[0] = serializers
        arguments[1] = lambda(listOf(functionType, list), any, suspending) { (f, args) ->
          irCall(invoke(arity), any).apply {
            dispatchReceiver = irGet(f)
            for (i in 0 until arity) {
              arguments[i + 1] = irCall(apis.listGetFunction, any).apply {
                dispatchReceiver = irGet(args)
                arguments[1] = irInt(i)
              }
            }
          }
        }
        arguments[2] = lambda(listOf(callType), functionType, false) { (call) ->
          lambda(parameters, any, suspending) { args ->
            irCall(invoke(1), any).apply {
              dispatchReceiver = irGet(call)
              arguments[1] = irCall(apis.listOfFunction, list).apply {
                typeArguments[0] = any
                arguments[0] = irVararg(any, args.map { irGet(it) })
              }
            }
          }
        }
      }
    }

  private fun invoke(n: Int) = function(n).functions.single { it.name.asString() == "invoke" }.symbol

  private fun IrBuilderWithScope.lambda(
    inputs: List<IrType>,
    output: IrType,
    isSuspending: Boolean,
    body: IrBuilderWithScope.(List<IrValueParameter>) -> IrExpression,
  ): IrExpression {
    val declaration = context.irFactory.buildFun {
      name = SpecialNames.ANONYMOUS
      visibility = DescriptorVisibilities.LOCAL
      origin = IrDeclarationOrigin.LOCAL_FUNCTION_FOR_LAMBDA
      returnType = output
      isSuspend = isSuspending
    }
    declaration.parent = scope.scopeOwnerSymbol.owner as IrDeclarationParent
    inputs.forEachIndexed { i, type -> declaration.addValueParameter(Name.identifier("p$i"), type) }
    declaration.irFunctionBody(context, declaration.symbol) {
      +irReturn(body(declaration.parameters))
    }
    val klass = when {
      isSuspending -> builtIns.suspendFunctionN(inputs.size)
      else -> builtIns.functionN(inputs.size)
    }
    return IrFunctionExpressionImpl(
      startOffset = startOffset,
      endOffset = endOffset,
      type = klass.typeWith(inputs + output),
      function = declaration,
      origin = IrStatementOrigin.LAMBDA,
    )
  }
}

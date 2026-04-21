package sconeplayer.shared

import scala.quoted.*
import scala.scalajs.js

object JsNativeLiteral:
  inline def checked[A <: js.Object](inline literal: js.Dynamic): A =
    ${ checkedImpl[A]('literal) }

  private def checkedImpl[A <: js.Object: Type](
      literal: Expr[js.Dynamic]
  )(using Quotes): Expr[A] =
    import quotes.reflect.*

    def strip(term: Term): Term =
      term match
        case Inlined(_, _, inner) => strip(inner)
        case Typed(inner, _)      => strip(inner)
        case Block(Nil, inner)    => strip(inner)
        case _                    => term

    def isJsDynamicLiteral(term: Term): Boolean =
      term.symbol.fullName == "scala.scalajs.js.Dynamic$.literal$.applyDynamicNamed"

    def extractFields(term: Term): List[(String, Term)] =
      strip(term) match
        case Apply(function, Typed(Repeated(args, _), _) :: _) if isJsDynamicLiteral(function) =>
          def err(expr: Expr[Any]): Nothing =
            report.errorAndAbort(
              s"""Expected a expression `'{ ("key", $$value: js.Any) }`, found: ${expr.show}\n${expr.asTerm.toString}""",
              expr
            )
          args.view
            .map(_.asExpr)
            .map {
              case expr @ '{ ($name, $value: js.Any) } =>
                name.asTerm match
                  case Literal(StringConstant(name)) =>
                    name -> value.match
                      case '{ scala.scalajs.js.Any.fromUnit($pre) } =>
                        pre.asTerm
                      case '{ scala.scalajs.js.Any.fromBoolean($pre) } =>
                        pre.asTerm
                      case '{ scala.scalajs.js.Any.fromByte($pre) } =>
                        pre.asTerm
                      case '{ scala.scalajs.js.Any.fromShort($pre) } =>
                        pre.asTerm
                      case '{ scala.scalajs.js.Any.fromInt($pre) } =>
                        pre.asTerm
                      case '{ scala.scalajs.js.Any.fromFloat($pre) } =>
                        pre.asTerm
                      case '{ scala.scalajs.js.Any.fromDouble($pre) } =>
                        pre.asTerm
                      case '{ scala.scalajs.js.Any.fromString($pre) } =>
                        pre.asTerm
                      case _ =>
                        value.asTerm
                  case other => err(expr)
              case other =>
                err(other)
            }
            .toList
        case Apply(function, _) =>
          report.errorAndAbort(
            s"Expected a direct js.Dynamic.literal(...) expression, found call to ${function.symbol.fullName}.",
            function.pos
          )
        case other =>
          report.errorAndAbort(
            s"Expected a direct js.Dynamic.literal(...) expression, found: ${other.show}",
            other.pos
          )

    def functionType(params: List[TypeRepr], result: TypeRepr): TypeRepr =
      val arity = params.length
      if arity > 22 then
        report.errorAndAbort(
          s"Cannot check JS function members with arity $arity; Scala.js FunctionN only supports arities up to 22.",
          literal
        )
      Symbol
        .requiredClass(s"scala.scalajs.js.Function$arity")
        .typeRef
        .appliedTo(params :+ result)

    def expectedValueType(member: Symbol, ownerType: TypeRepr): TypeRepr =
      ownerType.memberType(member).dealias match
        case methodType: MethodType =>
          functionType(methodType.paramTypes, methodType.resType)
        case termType => termType

    val targetType   = TypeRepr.of[A]
    val targetSymbol = targetType.typeSymbol

    def publicMembers(owner: Symbol): List[Symbol] =
      (owner.declaredFields ++ owner.declaredMethods)
        .filterNot(_.flags.is(Flags.Private))
        .filterNot(_.flags.is(Flags.Protected))
        .filterNot(_.flags.is(Flags.Synthetic))
        .filterNot(_.name == "<init>")
        .sortBy(_.name)

    val fields = extractFields(literal.asTerm)
    fields
      .groupBy(_._1)
      .collectFirst {
        case (name, values) if values.lengthCompare(1) > 0 =>
          report.errorAndAbort(
            s"Duplicate JS literal member '$name' for ${targetType.show}.",
            values.tail.head._2.pos
          )
      }
    val provided = fields.toMap
    val required =
      publicMembers(targetSymbol).map(symbol => symbol.name -> symbol).toMap

    val missing   = required.keySet.diff(provided.keySet).toList.sorted
    val extra     = provided.keySet.diff(required.keySet).toList.sorted
    var hasErrors = missing.nonEmpty || extra.nonEmpty

    if missing.nonEmpty then
      report.error(
        s"JS literal for ${targetType.show} is missing: ${missing.mkString(", ")}",
        literal
      )
    if extra.nonEmpty then
      report.error(
        s"JS literal for ${targetType.show} has unknown member(s): ${extra.mkString(", ")}",
        literal
      )

    fields.foreach { case (name, value) =>
      required.get(name).foreach { member =>
        val expected = expectedValueType(member, targetType)
        val actual   = value.tpe.widen.dealias
        if !(actual <:< expected) then
          report.error(
            s"JS literal member '$name' has type ${actual.show}, expected ${expected.show}.",
            value.pos
          )
          hasErrors = true
      }
    }

    if hasErrors then
      report.errorAndAbort(
        s"JS literal does not conform to ${targetType.show}.",
        literal
      )

    '{ $literal.asInstanceOf[A] }

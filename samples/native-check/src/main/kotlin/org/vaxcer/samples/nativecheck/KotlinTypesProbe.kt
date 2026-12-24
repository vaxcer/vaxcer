@file:Suppress("DEPRECATION") // Exercise the legacy controller marker in the native image.

package org.vaxcer.samples.nativecheck

import kotlinx.serialization.Serializable
import org.vaxcer.web.annotation.GetMapping
import org.vaxcer.web.annotation.PostMapping
import org.vaxcer.web.annotation.RequestBody
import org.vaxcer.web.annotation.RequestMapping
import org.vaxcer.web.annotation.RestController
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.uuid.Uuid

// verify.py compares the generated serializers' output with the JVM responses.
@Serializable
data class DurationBox(val value: Duration)

@Serializable
data class UIntBox(val value: UInt, val big: ULong)

@Serializable
data class CharBox(val value: Char)

@Serializable
data class Bounds<T>(val start: T, val end: T)

@Serializable
data class RangeBox(val value: Bounds<Int>)

@Serializable
data class ArraysBox(val ints: IntArray, val strings: Array<String>)

@Serializable
data class IndexedItem(val index: Int, val value: String)

@Serializable
data class IndexedBox(val value: List<IndexedItem>)

@Serializable
data class PairListBox(val value: List<Pair<String, Int>>)

@Serializable
data class UuidBox(val value: Uuid)

@Serializable
data class RegexBox(val value: String)

@Serializable
data class NullableBox(val value: Duration?)

@Serializable
@JvmInline
value class Sku(val code: String)

@Serializable
data class SkuBox(val value: Sku)

@Serializable
data class MoreRangesBox(val longs: Bounds<Long>, val chars: Bounds<Char>, val doubles: Bounds<Double>)

@Serializable
data class InstantBox(val value: kotlin.time.Instant)

@RestController
@RequestMapping("/probe")
class KotlinTypesProbe {
    @GetMapping("/duration") fun duration() = DurationBox(1500.milliseconds)
    @GetMapping("/uint") fun uint() = UIntBox(7u, 9uL)
    @GetMapping("/char") fun char() = CharBox('x')
    @GetMapping("/range") fun range() = RangeBox(Bounds(1, 3))
    @GetMapping("/arrays") fun arrays() = ArraysBox(intArrayOf(1, 2), arrayOf("a"))
    @GetMapping("/indexed") fun indexed() = IndexedBox(listOf("a", "b").mapIndexed(::IndexedItem))
    @GetMapping("/pairs") fun pairs() = PairListBox(listOf("a" to 1))
    @GetMapping("/uuid") fun uuid() = UuidBox(Uuid.parse("550e8400-e29b-41d4-a716-446655440000"))
    @GetMapping("/regex") fun regex() = RegexBox(Regex("a+").pattern)
    @GetMapping("/nullable") fun nullable() = NullableBox(null)
    @GetMapping("/sku") fun sku() = SkuBox(Sku("S-1"))
    @GetMapping("/reversed") fun reversed(): List<Int> = listOf(1, 2, 3).asReversed()
    @GetMapping("/deque") fun deque(): List<Int> = ArrayDeque(listOf(1, 2))
    @GetMapping("/sequence-list") fun sequenceList(): List<Int> = generateSequence(1) { it + 1 }.take(3).toList()
    @GetMapping("/unit") fun unit() {}
    @GetMapping("/as-list") fun asList(): List<Int> = intArrayOf(1, 2).asList()
    @GetMapping("/with-default") fun withDefault(): Map<String, Int> = mapOf("a" to 1).withDefault { 0 }
    @GetMapping("/more-ranges") fun moreRanges() = MoreRangesBox(Bounds(1L, 2L), Bounds('a', 'b'), Bounds(1.0, 2.0))
    @GetMapping("/instant") fun instant() = InstantBox(kotlin.time.Instant.fromEpochSeconds(1))

    @PostMapping("/duration") fun echoDuration(@RequestBody body: DurationBox) = body
    @PostMapping("/uint") fun echoUInt(@RequestBody body: UIntBox) = body
    @PostMapping("/range") fun echoRange(@RequestBody body: RangeBox) = body
    @PostMapping("/pairs") fun echoPairs(@RequestBody body: PairListBox) = body
    @PostMapping("/pair") fun echoPair(@RequestBody body: Pair<String, Int>) = body
    @PostMapping("/sku") fun echoSku(@RequestBody body: SkuBox) = body
    @PostMapping("/uuid") fun echoUuid(@RequestBody body: UuidBox) = body
}

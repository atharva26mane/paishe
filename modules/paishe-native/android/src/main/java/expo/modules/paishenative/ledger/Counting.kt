package expo.modules.paishenative.ledger

/**
 * Which of the payments that might be the same are counted while he hasn't answered.
 *
 * Two payments with an open question between them are counted once. Two without one (different ref
 * numbers or accounts, more than a day apart, or he said Different) are certainly two. So what counts
 * is the largest set of payments with no open question between any of them. Pure Kotlin.
 */
internal object Counting {
  /** [gone]: known to add nothing (deleted, or reversed). [answered]: he filled it in, so prefer it. */
  class Node(val id: Long, val at: Long, val gone: Boolean, val answered: Boolean)

  /** More choices than this at one moment and the best ones are kept. Only hundreds of equal payments in a day get there. */
  private const val MAX_STATES = 1500

  private class Chosen(val node: Int, val before: Chosen?)

  private class State(val size: Int, val gone: Int, val answered: Int, val rank: Long, val chosen: Chosen?) : Comparable<State> {
    override fun compareTo(other: State): Int {
      if (size != other.size) return size.compareTo(other.size)
      if (gone != other.gone) return gone.compareTo(other.gone)
      if (answered != other.answered) return answered.compareTo(other.answered)
      return other.rank.compareTo(rank) // the older ones stay counted
    }
  }

  /** The payments that wait (are not counted). */
  fun held(nodes: Collection<Node>, edges: List<Pair<Long, Long>>): Set<Long> {
    val byId = nodes.associateBy { it.id }
    val next = HashMap<Long, MutableSet<Long>>()
    for ((a, b) in edges) {
      if (a == b || a !in byId || b !in byId) continue
      next.getOrPut(a) { HashSet() }.add(b)
      next.getOrPut(b) { HashSet() }.add(a)
    }
    val out = HashSet<Long>()
    val done = HashSet<Long>()
    for (start in next.keys.sorted()) {
      if (!done.add(start)) continue
      val group = mutableListOf(start)
      var i = 0
      while (i < group.size) for (n in next[group[i++]]!!) if (done.add(n)) group.add(n)
      out += heldIn(group.map { byId[it]!! }, next)
    }
    return out
  }

  private fun heldIn(group: List<Node>, next: Map<Long, Set<Long>>): Set<Long> {
    val nodes = group.sortedWith(compareBy({ it.at }, { it.id }))
    val index = HashMap<Long, Int>()
    nodes.forEachIndexed { i, n -> index[n.id] = i }
    val rank = HashMap<Long, Long>()
    group.map { it.id }.sorted().forEachIndexed { i, id -> rank[id] = i.toLong() }
    val near = nodes.map { n -> next[n.id]!!.map { index[it]!! }.toSet() }
    val last = near.map { it.max() }

    // Walk through time; only chosen payments that still have a look-alike ahead need remembering.
    var states = HashMap<List<Int>, State>()
    states[emptyList()] = State(0, 0, 0, 0, null)
    for (i in nodes.indices) {
      val n = nodes[i]
      val after = HashMap<List<Int>, State>(states.size * 2)
      fun offer(ahead: List<Int>, s: State) {
        val key = ahead.filter { last[it] > i }
        val old = after[key]
        if (old == null || s > old) after[key] = s
      }
      for ((ahead, s) in states) {
        offer(ahead, s)
        if (ahead.none { it in near[i] }) {
          offer(
            ahead + i,
            State(s.size + 1, s.gone + (if (n.gone) 1 else 0), s.answered + (if (n.answered) 1 else 0), s.rank + rank[n.id]!!, Chosen(i, s.chosen)),
          )
        }
      }
      states = if (after.size <= MAX_STATES) after else {
        HashMap<List<Int>, State>().also { m -> after.entries.sortedByDescending { it.value }.take(MAX_STATES).forEach { m[it.key] = it.value } }
      }
    }
    val counted = HashSet<Int>()
    var c = states.values.max().chosen
    while (c != null) { counted.add(c.node); c = c.before }

    val held = nodes.indices.filter { it !in counted && !nodes[it].gone }.toMutableSet()
    // A deleted payment that isn't in the set is one of those that are: that one adds nothing either.
    val takenBy = HashMap<Int, Int>()
    fun take(g: Int, seen: MutableSet<Int>): Boolean {
      val options = near[g].filter { it in counted && !nodes[it].gone }.sortedWith(compareBy({ nodes[it].answered }, { -nodes[it].id }))
      for (o in options) {
        if (!seen.add(o)) continue
        val by = takenBy[o]
        if (by == null || take(by, seen)) { takenBy[o] = g; return true }
      }
      return false
    }
    for (g in nodes.indices) if (nodes[g].gone && g !in counted) take(g, HashSet())
    held += takenBy.keys
    return held.map { nodes[it].id }.toSet()
  }
}

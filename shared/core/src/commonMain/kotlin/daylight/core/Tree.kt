package daylight.core

/** Iterative traversals keep both deep trees and wide lists safe. */
class Tree(private val tasks: Map<String, Task>) {
    private val children = tasks.values.filter { it.deletedAt == null }.groupBy { it.parentId }
    fun childrenOf(id: String?) = children[id].orEmpty().sortedBy { it.order }

    fun ancestors(id: String): Sequence<String> = generateSequence(tasks[id]?.parentId) { tasks[it]?.parentId }
    fun related(a: String, b: String) = a == b || a in ancestors(b) || b in ancestors(a)

    fun branch(id: String): List<Task> {
        val queue = mutableListOf(tasks.getValue(id))
        var i = 0
        while (i < queue.size) queue.addAll(childrenOf(queue[i++].id))
        return queue
    }

    fun checkDependency(from: String, to: String, links: Collection<Dependency>) {
        require(!related(from, to)) { "A task can’t wait on its own steps, or a step on its own task." }
        val bySource = links.groupBy { it.from }
        val stack = mutableListOf(to)
        val seen = mutableSetOf<String>()
        while (stack.isNotEmpty()) {
            val node = stack.removeAt(stack.lastIndex)
            require(node != from) { "Those tasks would end up waiting on each other." }
            if (seen.add(node)) stack.addAll(bySource[node].orEmpty().map { it.to })
        }
    }

    fun recompute(dest: MutableMap<String, Task>, at: Long) {
        val ordered = children[null].orEmpty().toMutableList()
        var i = 0
        while (i < ordered.size) ordered.addAll(children[ordered[i++].id].orEmpty())
        require(ordered.size == tasks.values.count { it.deletedAt == null }) { "Invalid task hierarchy" }
        for (item in ordered.asReversed()) {
            val steps = children[item.id].orEmpty()
            val total = if (steps.isEmpty()) 1 else steps.sumOf { dest.getValue(it.id).total }
            val count = if (steps.isEmpty()) if (item.done) 1 else 0 else steps.sumOf { dest.getValue(it.id).completed }
            if (item.total != total || item.completed != count || item.done != (total == count)) {
                dest[item.id] = item.mark(count == total, at).copy(total = total, completed = count)
            }
        }
    }
}

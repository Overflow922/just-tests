package dev.testingsuite.tooling

import dev.testingsuite.model.Config
import dev.testingsuite.model.Endpoints
import dev.testingsuite.model.Group
import dev.testingsuite.model.Origin
import dev.testingsuite.model.Point

/** What scan did to endpoints.yaml. */
internal class MergeResult(
    val endpoints: Endpoints,
    /** Added, changed and removed entries, one line each, for the report. */
    val changes: List<String>,
    /** Things scan cannot decide: a manual entry with the id of a found one. */
    val problems: List<String>,
)

/**
 * Puts what the scanner found into endpoints.yaml by the rules of docs/schema/README.md:
 *
 * - `origin: manual` groups are not touched;
 * - of `origin: scan` groups, scan owns `binding`, `source` and whether the entry is there: it adds what is new,
 *   updates what changed and removes what is gone;
 * - people own `javaName`, `ignore`, `note` and `payloadType`: scan keeps them, and only fills `javaName` of a new entry;
 * - `scan.exclude` of config.yaml keeps points out.
 */
internal object ScanMerge {
    fun merge(file: Endpoints?, found: List<Group>, adapter: String, version: String, config: Config): MergeResult {
        val changes = ArrayList<String>()
        val problems = ArrayList<String>()
        val existing = file?.groups.orEmpty()
        val manual = existing.filter { it.origin == Origin.MANUAL }
        val scanned = existing.filter { it.origin == Origin.SCAN }.associateBy { it.id }
        val takenNames = existing.map { it.javaName }.toMutableSet()

        val result = ArrayList<Group>(manual)
        val seen = HashSet<String>()
        for (group in found.sortedBy { it.id }) {
            val points = group.points.filter { !config.excludedFromScan(group.address(it)) }
            if (points.isEmpty()) continue
            seen += group.id
            if (manual.any { it.id == group.id }) {
                problems += "${group.id} is in endpoints.yaml as 'origin: manual', and scan has found it too: delete the manual entry, scan owns it now"
                continue
            }
            val old = scanned[group.id]
            if (old == null) {
                val name = unique(group.javaName, takenNames)
                result += group.copy(javaName = name, points = points.sortedBy { it.id })
                changes += "added ${group.id} as $name, with ${points.joinToString { it.id }}"
                continue
            }
            result += old.copy(source = group.source, points = mergePoints(old, points, changes))
            if (old.source != group.source) changes += "${group.id}: source is now ${group.source?.className}"
        }
        for (old in scanned.values.sortedBy { it.id }) {
            if (old.id !in seen) changes += "removed ${old.id}: the application does not have it any more"
        }
        val merged = Endpoints(version, adapter, result).sorted()
        return MergeResult(merged, changes, problems)
    }

    private fun mergePoints(old: Group, found: List<Point>, changes: MutableList<String>): List<Point> {
        val byId = old.points.associateBy { it.id }
        val taken = old.points.map { it.javaName }.toMutableSet()
        val points = ArrayList<Point>()
        for (p in found.sortedBy { it.id }) {
            val previous = byId[p.id]
            when {
                previous == null -> {
                    val name = unique(p.javaName, taken)
                    points += p.copy(javaName = name)
                    changes += "added ${old.address(p)} as $name"
                }
                else -> {
                    points += previous.copy(binding = p.binding)
                    if (previous.binding != p.binding) changes += "changed ${old.address(p)}"
                }
            }
        }
        val foundIds = found.map { it.id }.toSet()
        old.points.filter { it.id !in foundIds }.forEach { changes += "removed ${old.address(it)}: the application does not have it any more" }
        return points
    }

    private fun unique(name: String, taken: MutableSet<String>): String {
        var candidate = name
        var n = 2
        while (!taken.add(candidate)) candidate = name + n++
        return candidate
    }
}

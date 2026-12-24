package app.fds.relay

/** Exact local resources, no wildcard or path-prefix access. */
internal class ResourceScope private constructor(
    private val packages: Set<String>,
    private val snapshots: Set<String>,
    private val pythonDigests: Set<String>
) {
    fun screenPackages(): Set<String> = packages.toSet()
    fun snapshotIds(): Set<String> = snapshots.toSet()
    fun pythonDigestIds(): Set<String> = pythonDigests.toSet()
    fun allowsPythonDigest(id: String): Boolean = id in pythonDigests
    fun allowsScreen(packageName: String): Boolean = packageName in packages
    fun allowsSnapshot(id: String): Boolean = id in snapshots

    /** A child may retain or drop resources; never add a target. */
    fun narrow(screenPackages: Set<String>, snapshotIds: Set<String> = emptySet(),
               pythonDigestIds: Set<String> = emptySet()): ResourceScope? {
        val requested = create(screenPackages, snapshotIds, pythonDigestIds) ?: return null
        return if (packages.containsAll(requested.packages) &&
            snapshots.containsAll(requested.snapshots) &&
            pythonDigests.containsAll(requested.pythonDigests)) requested else null
    }

    companion object {
        private val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
        private val SNAPSHOT = Regex("[a-f0-9]{64}")
        fun none() = ResourceScope(emptySet(), emptySet(), emptySet())
        fun create(screenPackages: Set<String>, snapshotIds: Set<String> = emptySet(),
                   pythonDigestIds: Set<String> = emptySet()): ResourceScope? {
            if (screenPackages.size > 128 || snapshotIds.size > 16 || pythonDigestIds.size > 16) return null
            val packages = screenPackages.toSet()
            val snapshots = snapshotIds.toSet()
            val pythonDigests = pythonDigestIds.toSet()
            if (packages.size > 128 || packages.any { it.length > 255 || !PACKAGE.matches(it) } ||
                snapshots.size > 16 || snapshots.any { !SNAPSHOT.matches(it) } ||
                pythonDigests.size > 16 || pythonDigests.any { !SNAPSHOT.matches(it) }) return null
            return ResourceScope(packages, snapshots, pythonDigests)
        }
    }
}

// Deterministically partitions compiled top-level test classes across SHARD_TOTAL shards.
// Every compiled top-level class in testClassesDirs is assigned to exactly one shard.
def rawIndex = System.getenv("SHARD_INDEX")
def rawTotal = System.getenv("SHARD_TOTAL")
if (rawIndex == null || rawTotal == null) {
    throw new GradleException("SHARD_INDEX and SHARD_TOTAL environment variables are required")
}
def shardIndex = Integer.parseInt(rawIndex)
def shardTotal = Integer.parseInt(rawTotal)
if (shardTotal < 1 || shardIndex < 0 || shardIndex >= shardTotal) {
    throw new GradleException("Invalid shard specification: ${shardIndex}/${shardTotal}")
}

allprojects {
    tasks.withType(Test).configureEach {
        doFirst {
            def topLevelClasses = new TreeSet<String>()
            testClassesDirs.files.each { root ->
                if (root.exists()) {
                    root.eachFileRecurse { f ->
                        if (f.isFile() && f.name.endsWith(".class") && !f.name.contains("\$")) {
                            def rel = root.toPath().relativize(f.toPath()).toString().replace("\\", "/")
                            topLevelClasses.add(rel)
                        }
                    }
                }
            }
            if (topLevelClasses.isEmpty()) {
                throw new GradleException("No compiled test classes found to shard")
            }
            def list = topLevelClasses.toList()
            def kept = 0
            list.eachWithIndex { rel, idx ->
                if (idx % shardTotal == shardIndex) {
                    kept++
                } else {
                    exclude(rel)
                    exclude(rel.replace(".class", "\$*.class"))
                }
            }
            logger.lifecycle("Test shard ${shardIndex}/${shardTotal}: running ${kept} of ${list.size()} top-level classes")
        }
    }
}

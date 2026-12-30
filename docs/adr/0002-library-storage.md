# 0002: Library bodies and index

**Status:** Retrospective. The format and commit order are observable in [LibraryStore](../../native-app/src/main/kotlin/org/beuke/localreader/LibraryStore.kt); the comparison below is a current engineering assessment, not historical intent.

**Context and constraints.** The library must list titles and progress without reading all book text and must retain the legacy source through migration. An article has both a metadata entry and a potentially large body.

**Selected approach.** Keep bodies in per-ID files and replace the metadata index with `AtomicFile`. Add writes the body before committing the index; delete removes the reference first. Publish in-memory state after the index write. Serialize access through one store instance per directory.

**Alternatives and trade-offs.** A single JSON document is simple to copy but would rewrite large texts on progress updates. A transactional database could support indexed queries, multi-record updates and more efficient checkpoints at scale; adopting it now would require a migration and new compatibility tests. The current format is easy to inspect, but checkpoints rewrite metadata and cross-file operations are not a single transaction. Interruption can leave unreferenced files. Reconsider the choice if measured index-write costs, larger libraries or multiple writers require stronger guarantees.

See [recovery semantics](../DATA_FLOW.md) and the [decision index](README.md).

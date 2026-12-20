# R8 runs on release builds (minify and resource shrinking). Nothing extra is needed: the libraries ship
# consumer rules that cover what we use, checked against the release mapping of a real build:
#   - kotlinx-serialization: keeps the generated $$serializer classes and companions of @Serializable wire types
#   - Room: the generated TrackkyDatabase_Impl and DAOs are kept
#   - Tink: protobuf-lite message fields (tink-android's protobuf.pro)
#   - WorkManager: ListenableWorker subclasses (SyncWorker, MidnightWorker)
#   - Glance receiver, QS tiles, activities: kept through the manifest by AAPT2
# Add a rule here only when a release build is proven to crash without it, and say why.

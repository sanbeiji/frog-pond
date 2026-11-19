package com.frogpond.editor

/**
 * Compile-time feature flags controlling Post-MVP capabilities.
 *
 * The MVP ("Local-First LilyPond Studio") hides placeholder AI & Cloud Sync UI surfaces while
 * keeping the underlying architecture modular for Post-MVP Phase 2 (BYOK AI Composition Assistant)
 * and Post-MVP Phase 4 (Off-Device Cloud Storage, Sync & Sharing).
 */
object FrogPondFeatureFlags {
  /** Post-MVP Phase 2: Self-correcting BYOK AI composition assistant. */
  const val enableAiAssistant: Boolean = false

  /** Post-MVP Phase 4: Off-device cloud storage, sync & sharing (including GitHub). */
  const val enableCloudSync: Boolean = false
}

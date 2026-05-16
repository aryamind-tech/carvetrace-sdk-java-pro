/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 *
 * This file is part of Carvetrace commercial software.
 * Use is governed by the proprietary license at the repository root
 * (see LICENSE file). Commercial license terms apply.
 *
 * Unauthorized copying, distribution, modification, or use of this
 * file, via any medium, is strictly prohibited.
 */

/**
 * Adapter-agnostic Witness core.
 *
 * <p>Defines two SPIs that bracket the proof pipeline:
 *
 * <ul>
 *   <li>{@link com.carvetrace.sdk.packager.EventSource} — INPUT side. Each Witness Docker image bundles
 *       exactly one implementation, selected at build time via Maven profile. Implementations live
 *       in the sibling {@code carvetrace-adapters} repository.
 *   <li>{@link com.carvetrace.sdk.packager.CarvePackagerWriter} — OUTPUT side. Multiple implementations coexist in
 *       the classpath; the active one is selected at runtime via the {@code output.type} field of
 *       {@link com.carvetrace.sdk.packager.WitnessConfig}. Implementations live in {@code
 *       com.carvetrace.sdk.packager.sink} (filesystem, no external deps) and in sibling modules ({@code
 *       witness-sink-s3}, etc.).
 * </ul>
 *
 * <p>See {@code SPEC_DECISIONS.md} D25 (per-adapter Docker images) and D31 (build-time fixed inputs
 * vs runtime-configurable outputs).
 */
package com.carvetrace.sdk.packager;

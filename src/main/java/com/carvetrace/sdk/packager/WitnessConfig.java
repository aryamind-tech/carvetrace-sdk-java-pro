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
package com.carvetrace.sdk.packager;

/**
 * Top-level configuration aggregator. Combines an {@link SourceConfig} (input adapter) and an
 * {@link OutputConfig} (output destination) into the single object that {@link CarvePackager}
 * consumes.
 *
 * <p>Real fields land in week-6 sub-prompt 06.03 alongside the YAML loader.
 */
public interface WitnessConfig {

    SourceConfig source();

    OutputConfig output();
}

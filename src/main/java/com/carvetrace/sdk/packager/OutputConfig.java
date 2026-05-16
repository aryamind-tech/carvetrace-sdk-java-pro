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
 * Configuration for the active output destination.
 *
 * <p>Concrete shape varies by output type. Implementations down-cast or use type- specific
 * accessors. Real shape lands in week-6 sub-prompt 06.02b.
 */
public interface OutputConfig {

    /**
     * Output type identifier matching the YAML config field (e.g. {@code "filesystem"}, {@code
     * "s3"}, {@code "gcs"}).
     */
    String type();
}

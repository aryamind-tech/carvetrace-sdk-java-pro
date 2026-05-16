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
 * Aggregation Producer runtime (T11/T12). Bridges the {@code @CarveAggregationProducer} declaration
 * to the producer write path: durable per-window join state in {@link
 * com.carvetrace.sdk.pro.aggregation.PartialAggregationStore}, automatic idempotency-token derivation, and
 * automatic {@code intendedAfter} population on the output event.
 */
package com.carvetrace.sdk.pro.aggregation;

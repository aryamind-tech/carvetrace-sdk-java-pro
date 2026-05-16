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

/** Runtime failure during {@link CarvePackager} processing. */
public class CarvePackagerException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public CarvePackagerException(String message) {
        super(message);
    }

    public CarvePackagerException(String message, Throwable cause) {
        super(message, cause);
    }
}

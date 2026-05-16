/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.anchor.publisher;

/**
 * Thrown by {@link AnchorPublisher} implementations when publication fails. The exception's
 * message is operator-actionable ; the cause carries the underlying transport / auth /
 * validation error.
 */
public class AnchorPublisherException extends Exception {

    public AnchorPublisherException(String message) {
        super(message);
    }

    public AnchorPublisherException(String message, Throwable cause) {
        super(message, cause);
    }
}

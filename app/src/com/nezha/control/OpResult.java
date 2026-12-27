package com.nezha.control;

/**
 * Simple immutable operation result shared across NezhaControl helpers.
 */
public final class OpResult {

    public final boolean ok;
    public final String message;

    public OpResult(boolean ok, String message) {
        this.ok = ok;
        this.message = message;
    }
}

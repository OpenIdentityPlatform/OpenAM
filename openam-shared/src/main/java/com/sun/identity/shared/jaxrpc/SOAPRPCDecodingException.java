/*
 * The contents of this file are subject to the terms of the Common Development and
 * Distribution License (the License). You may not use this file except in compliance with the
 * License.
 *
 * You can obtain a copy of the License at legal/CDDLv1.0.txt. See the License for the
 * specific language governing permission and limitations under the License.
 *
 * When distributing Covered Software, include this CDDL Header Notice in each file and include
 * the License file at legal/CDDLv1.0.txt. If applicable, add the following below the CDDL
 * Header, with the fields enclosed by brackets [] replaced by your own identifying
 * information: "Portions copyright [year] [name of copyright owner]".
 *
 * Copyright 2026 3A Systems, LLC.
 */
package com.sun.identity.shared.jaxrpc;

/** Indicates that a SOAP-RPC request could not be decoded. */
public final class SOAPRPCDecodingException extends Exception {

    private static final long serialVersionUID = 1L;
    private final boolean mustUnderstand;

    public SOAPRPCDecodingException(String message) {
        this(message, false);
    }

    SOAPRPCDecodingException(String message, boolean mustUnderstand) {
        super(message);
        this.mustUnderstand = mustUnderstand;
    }

    boolean isMustUnderstand() {
        return mustUnderstand;
    }
}

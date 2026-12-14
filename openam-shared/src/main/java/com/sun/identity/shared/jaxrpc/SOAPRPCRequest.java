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

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/** A decoded SOAP-RPC operation and its arguments at 1-based positions. */
public final class SOAPRPCRequest {

    private final String operation;
    private final Map<Integer, Object> arguments;

    public SOAPRPCRequest(String operation, Map<Integer, Object> arguments) {
        this.operation = Objects.requireNonNull(operation, "operation");
        this.arguments = Collections.unmodifiableMap(
            new TreeMap<>(Objects.requireNonNull(arguments, "arguments")));
    }

    public String getOperation() {
        return operation;
    }

    /** Returns the argument at a 1-based position, or {@code null} for an omitted argument. */
    public Object getArgument(int position) {
        return arguments.get(position);
    }

    /** Returns the supplied positions in ascending order. */
    public Set<Integer> getPositions() {
        return arguments.keySet();
    }
}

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
 * Copyright 2019 Open Identity Platform Community.
 * Portions Copyright 2025-2026 3A Systems, LLC.
 */

package org.openidentityplatform.openam.cassandra;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import jakarta.inject.Inject;

import org.apache.commons.lang3.Strings;
import org.forgerock.guice.core.InjectorHolder;
import org.forgerock.openam.tokens.CoreTokenField;

import com.datastax.oss.driver.api.core.CqlIdentifier;
import com.datastax.oss.driver.api.core.cql.Row;
import com.datastax.oss.driver.api.querybuilder.relation.Relation;
import com.datastax.oss.driver.internal.querybuilder.relation.DefaultColumnRelationBuilder;
import com.google.common.collect.HashMultimap;
import com.google.common.collect.SetMultimap;

import static com.datastax.oss.driver.api.querybuilder.QueryBuilder.*;

public class Filter {
	final DataLayerConfiguration dataLayerConfiguration;
	private boolean hasUserIdEquality;
	private final SetMultimap<String, Object> excludedValues = HashMultimap.create();

	
	@Inject
	public Filter(DataLayerConfiguration dataLayerConfiguration) {
		this.dataLayerConfiguration = dataLayerConfiguration;
	}

	
	@Override
	public String toString() {
		return "Filter [clauses=" + clauses + "]";
	}

	public Map<String,Object> field2value= new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
	public List<Relation> clauses= new ArrayList<>();
	public String getTable() {
		// The user view contains all token columns and partitions by user ID. Prefer the base key if supplied.
		if (hasUserIdEquality && !field2value.containsKey(CoreTokenField.TOKEN_ID.toString())) {
			return CoreTokenField.USER_ID.toString();
		}
		// Removing a negated predicate from CQL does not imply a view exists for the remaining field.
		if (field2value.size() == 1 && excludedValues.isEmpty()) {
			for (String field : field2value.keySet()) {
				if (!Strings.CI.equals("coreTokenId", field) && !Strings.CI.equals("coreTokenString13", field)) {
					return field;
				}
			}
		}
		return dataLayerConfiguration.getTableName();
	}
	
	public Boolean allowFilter() {
		// Additional predicates such as token type filter non-key columns within the user partition.
		return field2value.size() > 1 || Strings.CI.equals(getTable(), dataLayerConfiguration.getTableName());
	}
	
	public static Filter and(List<Filter> filters) {
		final Filter res=InjectorHolder.getInstance(Filter.class);
		for (Filter filter : filters) {
			res.clauses.addAll(filter.clauses);
			res.field2value.putAll(filter.field2value);
			res.hasUserIdEquality |= filter.hasUserIdEquality;
			res.excludedValues.putAll(filter.excludedValues);
		}
		return res;
	}
	
	public static Filter equality(String name, Object value) {
		final Filter res=InjectorHolder.getInstance(Filter.class); 
		res.field2value.put(name, value);
		res.hasUserIdEquality = CoreTokenField.USER_ID.toString().equalsIgnoreCase(name);
		res.clauses.add(new DefaultColumnRelationBuilder(CqlIdentifier.fromCql(name)).build("=", bindMarker(name))); 
		return res; 
	}
	
	static Filter notEqual(String name, Object value) {
		Filter filter = InjectorHolder.getInstance(Filter.class);
		filter.excludedValues.put(name, value);
		return filter;
	}

	Set<String> excludedColumns() {
		return excludedValues.keySet();
	}

	boolean excludes(Row row) {
		for (String column : excludedValues.keySet()) {
			// getObject preserves null for absent fields, including integers with no value.
			if (excludedValues.containsEntry(column, row.getObject(column))) {
				return true;
			}
		}
		return false;
	}

	public static Filter greaterThan(String name, Object value) {
		final Filter res=InjectorHolder.getInstance(Filter.class);
		res.field2value.put(name, value);
		res.clauses.add(new DefaultColumnRelationBuilder(CqlIdentifier.fromCql(name)).build(">", bindMarker(name))); 
		return res;
	}
	
	public static Filter greaterOrEqual(String name, Object value) {
		final Filter res=InjectorHolder.getInstance(Filter.class);
		res.field2value.put(name, value);
		res.clauses.add(new DefaultColumnRelationBuilder(CqlIdentifier.fromCql(name)).build(">=", bindMarker(name))); 
		return res;
	}
	
	public static Filter lessThan(String name, Object value) {
		final Filter res=InjectorHolder.getInstance(Filter.class);
		res.field2value.put(name, value);
		res.clauses.add(new DefaultColumnRelationBuilder(CqlIdentifier.fromCql(name)).build("<", bindMarker(name))); 
		return res;
	}
	
	public static Filter lessOrEqual(String name, Object value) {
		final Filter res=InjectorHolder.getInstance(Filter.class);
		res.field2value.put(name, value);
		res.clauses.add(new DefaultColumnRelationBuilder(CqlIdentifier.fromCql(name)).build("<=", bindMarker(name))); 
		return res;
	}
}

package com.steven.assets.service.srpp.decision;

import com.fasterxml.jackson.databind.JsonNode;

/** D-239: no rule queries, deducts, deduplicates on or blocks on unfilled broker orders for any leg. */
public final class SrppD239 {
    public static final String REASON="D239_PENDING_ORDERS_NOT_QUERIED";
    private SrppD239(){}
    public static boolean enabled(JsonNode model){
        JsonNode c=model==null?null:model.path("execution_policy").path("self_managed_funding_d238");
        return c!=null&&D238Subaccounts.enabled(model)&&c.path("pending_orders_never_required_all_legs_d239").isBoolean()&&c.path("pending_orders_never_required_all_legs_d239").booleanValue();
    }
    /** Same flag read from a frozen policy source's raw model bytes. */
    public static boolean enabledRaw(String rawModelBytes){return rawModelBytes!=null&&!rawModelBytes.isBlank()&&enabled(D238Subaccounts.model(rawModelBytes));}
}

package com.github.orgonag.fbclan.core;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import lombok.Value;
import lombok.AllArgsConstructor;

/** Separates HTTP delivery from the server's domain outcome. */
@Value
@AllArgsConstructor
public class ApiResult
{
    private static final JsonPrimitive OK = new JsonPrimitive("ok");
    int httpStatus;
    JsonElement body;
    String error;
    String contentRange;
    public ApiResult(int status, JsonElement body, String error) { this(status, body, error, null); }
    public long totalRows()
    {
        try { return contentRange == null ? -1 : Long.parseLong(contentRange.substring(contentRange.lastIndexOf('/') + 1)); }
        catch (RuntimeException e) { return -1; }
    }

    public boolean delivered() { return httpStatus >= 200 && httpStatus < 300 && error == null; }
    public boolean retryable() { return httpStatus == 0 || httpStatus == 429 || httpStatus >= 500; }
    public JsonObject object() { return body != null && body.isJsonObject() ? body.getAsJsonObject() : null; }

    // The board payload has no mandatory status.
    public JsonObject payload()
    {
        JsonObject reply = object();
        return delivered() && reply != null && (!reply.has("status") || OK.equals(reply.get("status"))) ? reply : null;
    }

    // Only RPCs with a defined acknowledgement may use this to retire queued work.
    public boolean acknowledged()
    {
        JsonObject reply = object();
        return delivered() && reply != null && OK.equals(reply.get("status"));
    }
}

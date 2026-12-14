package com.github.orgonag.fbclan.drops;

import com.github.orgonag.fbclan.core.Names;
import java.util.HashMap;
import java.util.Map;
import net.runelite.api.ItemComposition;
import net.runelite.client.game.ItemManager;

/** The client's pet items. Construct on the client thread, then share for capture and display. */
public final class PetCatalog
{
    private final Map<Integer, String> names = new HashMap<>();
    private final Map<String, Integer> ids = new HashMap<>();
    private final DropRates rates;

    PetCatalog(int[] pets, ItemManager items, DropRates rates)
    {
        this.rates = rates;
        for (int id : pets)
        {
            if (id <= 0 || names.containsKey(id)) continue;
            ItemComposition item = items.getItemComposition(id);
            String name = item == null ? "" : Names.untagged(item.getMembersName());
            if (name.isEmpty() || "null".equalsIgnoreCase(name)) continue;
            if (name.regionMatches(true, 0, "Pet ", 0, 4)) name = name.substring(4);
            names.put(id, name);
            ids.merge(Names.normalize(name), id, (a, b) -> 0);
        }
    }

    public int byName(String name)
    {
        String key = Names.normalize(name);
        return ids.getOrDefault(key.startsWith("pet ") ? key.substring(4) : key, 0);
    }

    public String name(int id)
    {
        return names.get(id);
    }

    public int bySource(String source)
    {
        return rates.petForSource(source, names.keySet());
    }
}

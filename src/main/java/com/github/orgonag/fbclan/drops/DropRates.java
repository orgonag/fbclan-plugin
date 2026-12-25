package com.github.orgonag.fbclan.drops;

import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;
import com.google.gson.reflect.TypeToken;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.Set;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.Value;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.EnumComposition;
import net.runelite.api.EnumID;
import net.runelite.api.ItemComposition;
import net.runelite.api.gameval.ItemID;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.ItemVariationMapping;

/**
 * "How rare is item X from source Y?" Backed by the bundled npc_drops.json:
 * the OSRS Wiki's monster drop tables (CC BY-NC-SA 3.0), parsed by
 * Flipping Utilities' parsed-osrs and compacted by the Dink plugin
 * (BSD-2-Clause, (c) Jake Barter). Lookup logic mirrors Dink's. A small
 * in-code supplement covers reward chests the wiki table lacks.
 *
 * Loaded once on the executor (~700 KB); lookups before that report
 * "unknown" rather than blocking.
 */
@Slf4j
@Singleton
public class DropRates
{
    private static final String RESOURCE = "/com/github/orgonag/fbclan/npc_drops.json";
    // Exact loot event names with a single possible pet absent from the NPC tables.
    private static final Map<String, Integer> EVENT_PETS = Map.ofEntries(
        Map.entry("Chambers of Xeric", ItemID.OLMPET),
        Map.entry("Theatre of Blood", ItemID.VERZIKPET),
        Map.entry("Tombs of Amascut", ItemID.WARDENPET_TUMEKEN),
        Map.entry("Fractured Archive", ItemID.OCELLUSPET),
        Map.entry("Fortis Colosseum", ItemID.SOLHEREDITPET),
        Map.entry("Maggot King", ItemID.MAGGOTKINGPET),
        Map.entry("Mad Angel", ItemID.MADANGELPET),
        Map.entry("Brutus", ItemID.COWBOSSPET),
        Map.entry("Demonic Brutus", ItemID.COWBOSSPET),
        Map.entry("Shellbane gryphon", ItemID.GRYPHONBOSSPET),
        Map.entry("Dusk", ItemID.DAWNPET),
        Map.entry("Reward cart (Wintertodt)", ItemID.PHOENIXPET),
        Map.entry("Supply crate (Wintertodt)", ItemID.PHOENIXPET),
        Map.entry("Reward pool (Tempoross)", ItemID.TEMPOROSSPET),
        Map.entry("Guardians of the Rift", ItemID.ABYSSALPET),
        Map.entry("Herbiboar", ItemID.HERBIBOARPET),
        Map.entry("Clue Scroll (Master)", ItemID.BLOODHOUND_PET),
        Map.entry("Spoils of war", ItemID.SOULWARSPET_BLUE),
        Map.entry(DropRules.GAUNTLET, ItemID.GAUNTLETPET),
        Map.entry(DropRules.CORRUPTED_GAUNTLET, ItemID.GAUNTLETPET));

    private final ItemManager itemManager;
    private final Gson gson;
    private PetCatalog pets;
    private volatile Map<String, Collection<Drop>> bySource = Collections.emptyMap();

    @Inject
    public DropRates(ItemManager itemManager, Gson gson)
    {
        this.itemManager = itemManager;
        this.gson = gson;
    }

    public void load()
    {
        if (!bySource.isEmpty())
        {
            return; // already parsed this client session
        }
        Map<String, List<RawDrop>> raw;
        try (InputStream is = DropRates.class.getResourceAsStream(RESOURCE);
             Reader reader = new BufferedReader(new InputStreamReader(
                 Objects.requireNonNull(is, "missing " + RESOURCE), StandardCharsets.UTF_8)))
        {
            raw = gson.fromJson(reader, new TypeToken<Map<String, List<RawDrop>>>() {}.getType());
        }
        catch (Exception e)
        {
            log.error("Failed to read drop rate table", e);
            return;
        }
        Map<String, Collection<Drop>> table = new HashMap<>(raw.size() * 2);
        raw.forEach((source, drops) -> {
            List<Drop> out = new ArrayList<>();
            for (RawDrop r : drops)
            {
                out.addAll(r.expand());
            }
            table.put(source, out);
        });
        // Reward chests: rates from the OSRS Wiki's Gauntlet reward pages.
        // Item ids: enhanced crystal weapon seed, crystal armour seed,
        // crystal weapon seed.
        table.put(DropRules.GAUNTLET, Arrays.asList(
            new Drop(25859, 1, 1, 1.0 / 2000), new Drop(23956, 1, 1, 1.0 / 120), new Drop(4207, 1, 1, 1.0 / 120)));
        table.put(DropRules.CORRUPTED_GAUNTLET, Arrays.asList(
            new Drop(25859, 1, 1, 1.0 / 400), new Drop(23956, 1, 1, 1.0 / 50), new Drop(4207, 1, 1, 1.0 / 50)));
        bySource = table;
        log.info("Loaded drop rates for {} sources", table.size());
    }

    // Client thread only. Do not cache an unavailable enum during game startup.
    public PetCatalog pets(Client client)
    {
        if (pets == null)
        {
            EnumComposition list = client.getEnum(EnumID.PETS);
            int[] ids = list == null ? null : list.getIntVals();
            if (ids == null || ids.length == 0) return null;
            pets = new PetCatalog(ids, itemManager, this);
        }
        return pets;
    }

    // A duplicate message identifies no item, so require a unique pet for this source.
    public int petForSource(String source, Set<Integer> petIds)
    {
        if (source == null || petIds == null || petIds.isEmpty()) return 0;
        int match = EVENT_PETS.getOrDefault(source, 0);
        for (Drop drop : bySource.getOrDefault(source, Collections.emptyList()))
        {
            if (!petIds.contains(drop.itemId)) continue;
            if (match != 0 && match != drop.itemId) return 0;
            match = drop.itemId;
        }
        return petIds.contains(match) ? match : 0;
    }

    // Probability (0..1) that one kill/completion of `source` yields this
    // item stack, or empty when unknown. Noted items resolve to the
    // unnoted id; charged/ornamented variants match by shared name.
    public OptionalDouble rarity(String source, int itemId, int quantity)
    {
        Collection<Drop> drops = bySource.get(source);
        if (drops == null || drops.isEmpty())
        {
            return OptionalDouble.empty();
        }
        ItemComposition comp = itemId >= 0 ? itemManager.getItemComposition(itemId) : null;
        int canonical = comp != null && comp.getNote() != -1 ? comp.getLinkedNoteId() : itemId;
        String itemName = comp != null ? comp.getMembersName() : "";
        Collection<Integer> variants = new HashSet<>(
            ItemVariationMapping.getVariations(ItemVariationMapping.map(canonical)));

        double total = 0;
        boolean any = false;
        for (Drop d : drops)
        {
            if (quantity < d.minQuantity || quantity > d.maxQuantity)
            {
                continue;
            }
            boolean match = d.itemId == itemId
                || (variants.contains(d.itemId)
                    && itemName.equals(itemManager.getItemComposition(d.itemId).getMembersName()));
            if (match)
            {
                total += d.probability;
                any = true;
            }
        }
        return any ? OptionalDouble.of(total) : OptionalDouble.empty();
    }

    @Value
    private static class Drop
    {
        int itemId;
        int minQuantity;
        int maxQuantity;
        double probability;
    }

    // One line of npc_drops.json: item id, denominator (1/d per roll),
    // optional roll count, and a fixed quantity or a min..max range.
    private static class RawDrop
    {
        @SerializedName("i") int itemId;
        @SerializedName("r") Integer rolls;
        @SerializedName("d") double denominator;
        @SerializedName("q") Integer quantity;
        @SerializedName("m") Integer quantMin;
        @SerializedName("n") Integer quantMax;

        // Multi-roll tables become one entry per possible success count,
        // each with the binomial probability of exactly that many hits.
        Collection<Drop> expand()
        {
            int rounds = rolls != null ? rolls : 1;
            int min = quantMin != null ? quantMin : (quantity != null ? quantity : 1);
            int max = quantMax != null ? quantMax : (quantity != null ? quantity : 1);
            double p = denominator > 0 ? 1 / denominator : 0;
            if (rounds <= 1)
            {
                return Collections.singletonList(new Drop(itemId, min, max, p));
            }
            List<Drop> out = new ArrayList<>(rounds);
            for (int k = 1; k <= rounds; k++)
            {
                out.add(new Drop(itemId, min * k, max * k, binomial(p, rounds, k)));
            }
            return out;
        }

        private static double binomial(double p, int n, int k)
        {
            double coeff = 1;
            for (int i = 1; i <= k; i++)
            {
                coeff = coeff * (n - k + i) / i;
            }
            return coeff * Math.pow(p, k) * Math.pow(1 - p, n - k);
        }
    }
}

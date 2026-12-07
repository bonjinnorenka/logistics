package com.logistics.pipe.requester;

import com.logistics.core.lib.platform.PlatformService;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** JEI-like requester search: AND terms, @mod/#tag lookup, registry ids and -exclusion. */
public final class RequesterSearchQuery {
    private final List<Term> positive;
    private final List<Term> negative;

    private RequesterSearchQuery(List<Term> positive, List<Term> negative) {
        this.positive = positive;
        this.negative = negative;
    }

    public static RequesterSearchQuery parse(String query) {
        List<Term> positive = new ArrayList<>();
        List<Term> negative = new ArrayList<>();
        if (query != null) {
            for (String raw : query.trim().split("\\s+")) {
                if (raw.isEmpty()) continue;
                boolean negated = raw.startsWith("-") && raw.length() > 1;
                String word = negated ? raw.substring(1) : raw;
                Term term = new Term(word);
                (negated ? negative : positive).add(term);
            }
        }
        return new RequesterSearchQuery(positive, negative);
    }

    public boolean isEmpty() {
        return positive.isEmpty() && negative.isEmpty();
    }

    public boolean test(ItemStack stack) {
        if (stack.isEmpty()) return false;
        for (Term term : positive) if (!term.test(stack)) return false;
        for (Term term : negative) if (term.test(stack)) return false;
        return true;
    }

    private static final class Term {
        private final String raw;
        private final String normalized;

        private Term(String raw) {
            this.raw = raw;
            this.normalized = raw.toLowerCase(Locale.ROOT);
        }

        boolean test(ItemStack stack) {
            ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
            if (raw.startsWith("@")) {
                String mod = normalized.substring(1);
                String namespace = id.getNamespace().toLowerCase(Locale.ROOT);
                String modName = PlatformService.INSTANCE.getModName(id.getNamespace()).toLowerCase(Locale.ROOT);
                return namespace.contains(mod) || modName.contains(mod);
            }
            if (raw.startsWith("#")) {
                var parsedTagId = com.logistics.core.lib.resource.ResourceId.tryParse(raw.substring(1));
                if (parsedTagId == null) return false;
                ResourceLocation tagId = parsedTagId.toIdentifier();
                TagKey<Item> tag = TagKey.create(Registries.ITEM, tagId);
                return stack.is(tag);
            }
            if (raw.indexOf(':') >= 0) {
                return id.toString().toLowerCase(Locale.ROOT).contains(normalized);
            }
            return stack.getHoverName().getString().toLowerCase(Locale.ROOT).contains(normalized)
                    || id.getPath().toLowerCase(Locale.ROOT).contains(normalized);
        }
    }
}

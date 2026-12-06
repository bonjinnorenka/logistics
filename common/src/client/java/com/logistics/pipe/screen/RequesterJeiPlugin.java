package com.logistics.pipe.screen;

import com.logistics.LogisticsMod;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.gui.handlers.IGhostIngredientHandler;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.recipe.IFocus;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.registration.IGuiHandlerRegistration;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/** Optional JEI bridge for the requester. Everything in the screen works when this class is absent. */
@JeiPlugin
public class RequesterJeiPlugin implements IModPlugin {
    private static IJeiRuntime runtime;

    @Override
    public ResourceLocation getPluginUid() {
        return LogisticsMod.modId("requester_jei").toIdentifier();
    }

    @Override
    public void registerGuiHandlers(IGuiHandlerRegistration registration) {
        registration.addGhostIngredientHandler(RequesterScreen.class, new GhostHandler());
    }

    @Override
    public void onRuntimeAvailable(IJeiRuntime jeiRuntime) {
        runtime = jeiRuntime;
    }

    @Override
    public void onRuntimeUnavailable() {
        runtime = null;
    }

    public static boolean showRecipes(ItemStack stack) {
        return show(stack, RecipeIngredientRole.OUTPUT);
    }

    public static boolean showUses(ItemStack stack) {
        return show(stack, RecipeIngredientRole.INPUT);
    }

    private static boolean show(ItemStack stack, RecipeIngredientRole role) {
        if (runtime == null || stack.isEmpty()) return false;
        IFocus<ItemStack> focus = runtime.getJeiHelpers().getFocusFactory()
                .createFocus(role, VanillaTypes.ITEM_STACK, stack.copy());
        runtime.getRecipesGui().show(List.of(focus));
        return true;
    }

    private static final class GhostHandler implements IGhostIngredientHandler<RequesterScreen> {
        @Override
        @SuppressWarnings("unchecked")
        public <I> List<Target<I>> getTargetsTyped(RequesterScreen screen, ITypedIngredient<I> ingredient, boolean doStart) {
            List<Target<I>> result = new ArrayList<>();
            ingredient.getIngredient(VanillaTypes.ITEM_STACK).ifPresent(stack -> {
                Rect2i area = screen.jeiDropArea();
                result.add(new Target<>() {
                    @Override public Rect2i getArea() { return area; }

                    @Override public void accept(I ingredient) {
                        if (ingredient instanceof ItemStack itemStack
                                && Minecraft.getInstance().screen instanceof RequesterScreen requester) {
                            requester.acceptJeiItem(itemStack);
                        }
                    }
                });
            });
            return result;
        }

        @Override
        public void onComplete() {}
    }
}

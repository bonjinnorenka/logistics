package com.logistics.pipe.screen;

import com.logistics.LogisticsMod;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.gui.builder.IClickableIngredientFactory;
import mezz.jei.api.gui.handlers.IGhostIngredientHandler;
import mezz.jei.api.gui.handlers.IGuiContainerHandler;
import mezz.jei.api.gui.handlers.IGuiProperties;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.recipe.IFocus;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.registration.IGuiHandlerRegistration;
import mezz.jei.api.runtime.IClickableIngredient;
import mezz.jei.api.runtime.IJeiRuntime;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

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
        registration.addGuiContainerHandler(RequesterScreen.class, new RequesterGuiHandler());
        // JEI can query before Screen.init assigns dimensions; invalid properties poison the first overlay update.
        registration.addGuiScreenHandler(RequesterScreen.class, screen ->
                screen.jeiScreenWidth() <= 1 || screen.jeiScreenHeight() <= 1
                        || screen.jeiGuiWidth() <= 1 || screen.jeiGuiHeight() <= 1
                        ? null : new RequesterGuiProperties(screen));
    }

    @Override
    public void onRuntimeAvailable(IJeiRuntime jeiRuntime) {
        runtime = jeiRuntime;
    }

    @Override
    public void onRuntimeUnavailable() {
        runtime = null;
    }

    public static boolean isShowRecipeKey(int keyCode, int scanCode) {
        return runtime != null && runtime.getKeyMappings().getShowRecipe()
                .isActiveAndMatches(InputConstants.getKey(keyCode, scanCode));
    }

    public static boolean isShowUsesKey(int keyCode, int scanCode) {
        return runtime != null && runtime.getKeyMappings().getShowUses()
                .isActiveAndMatches(InputConstants.getKey(keyCode, scanCode));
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

    public static boolean hasKeyboardFocus() {
        return runtime != null && runtime.getIngredientListOverlay().hasKeyboardFocus();
    }

    public static ItemStack itemStackUnderMouse() {
        if (runtime == null) return ItemStack.EMPTY;
        Optional<ITypedIngredient<?>> ingredient = runtime.getIngredientListOverlay().getIngredientUnderMouse();
        if (ingredient.isEmpty()) ingredient = runtime.getBookmarkOverlay().getIngredientUnderMouse();
        return ingredient
                .flatMap(typed -> typed.getIngredient(VanillaTypes.ITEM_STACK))
                .map(ItemStack::copy)
                .orElse(ItemStack.EMPTY);
    }

    private static final class RequesterGuiHandler implements IGuiContainerHandler<RequesterScreen> {
        @Override
        public List<Rect2i> getGuiExtraAreas(RequesterScreen screen) {
            return screen.jeiExtraAreas();
        }

        @Override
        public Optional<? extends IClickableIngredient<?>> getClickableIngredientUnderMouse(
                IClickableIngredientFactory factory, RequesterScreen screen, double mouseX, double mouseY) {
            return screen.jeiIngredientAt(mouseX, mouseY)
                    .flatMap(hit -> factory.createBuilder(hit.stack().copy()).buildWithArea(hit.area()));
        }
    }

    private static final class RequesterGuiProperties implements IGuiProperties {
        private final int guiLeft;
        private final int guiTop;
        private final int guiXSize;
        private final int guiYSize;
        private final int screenWidth;
        private final int screenHeight;

        private RequesterGuiProperties(RequesterScreen screen) {
            this.guiLeft = screen.jeiGuiLeft();
            this.guiTop = screen.jeiGuiTop();
            this.guiXSize = screen.jeiGuiWidth();
            this.guiYSize = screen.jeiGuiHeight();
            this.screenWidth = screen.jeiScreenWidth();
            this.screenHeight = screen.jeiScreenHeight();
        }

        @Override
        public Class<? extends net.minecraft.client.gui.screens.Screen> screenClass() {
            return RequesterScreen.class;
        }

        @Override
        public int guiLeft() {
            return guiLeft;
        }

        @Override
        public int guiTop() {
            return guiTop;
        }

        @Override
        public int guiXSize() {
            return guiXSize;
        }

        @Override
        public int guiYSize() {
            return guiYSize;
        }

        @Override
        public int screenWidth() {
            return screenWidth;
        }

        @Override
        public int screenHeight() {
            return screenHeight;
        }
    }

    private static final class GhostHandler implements IGhostIngredientHandler<RequesterScreen> {
        @Override
        @SuppressWarnings("unchecked")
        public <I> List<Target<I>> getTargetsTyped(RequesterScreen screen, ITypedIngredient<I> ingredient, boolean doStart) {
            List<Target<I>> result = new ArrayList<>();
            ingredient.getIngredient(VanillaTypes.ITEM_STACK).ifPresent(stack -> {
                for (Rect2i area : screen.jeiDropAreas()) {
                    result.add(new Target<>() {
                        @Override public Rect2i getArea() { return area; }

                        @Override public void accept(I ingredient) {
                            if (ingredient instanceof ItemStack itemStack
                                    && Minecraft.getInstance().screen instanceof RequesterScreen requester) {
                                requester.acceptJeiItem(itemStack);
                            }
                        }
                    });
                }
            });
            return result;
        }

        @Override
        public void onComplete() {}
    }
}

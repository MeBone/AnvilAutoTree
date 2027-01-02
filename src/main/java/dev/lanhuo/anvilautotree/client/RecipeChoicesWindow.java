package dev.lanhuo.anvilautotree.client;

import dev.lanhuo.anvilautotree.AnvilAutoTree;
import dev.lanhuo.anvilautotree.client.RecipeChoices.Choice;
import dev.lanhuo.anvilautotree.client.RecipeChoices.Kind;
import dev.lanhuo.anvilautotree.client.RecipeChoices.Page;
import dev.lanhuo.anvilautotree.net.CraftNodePayload;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.fml.ModList;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static dev.lanhuo.anvilautotree.client.RecipeChoices.text;

final class RecipeChoicesWindow {
    private static final int HEADER = 30, FOOTER = 30, MAX_ROWS = 7;
    private static final int INK = 0xFF242327, GREEN = 0xFF205138, BLUE = 0xFF204F78, PURPLE = 0xFF5A337C;
    private static final int STAR_WIDTH = 22;
    private static final int STAR_START = MAX_ROWS + 5;
    private static final Identifier STAR = Identifier.fromNamespaceAndPath(AnvilAutoTree.MOD_ID, "recipe_default");
    private static final Identifier STAR_OFF = Identifier.fromNamespaceAndPath(AnvilAutoTree.MOD_ID, "recipe_default_off");
    private static final ItemStack TABLE = new ItemStack(Items.CRAFTING_TABLE);
    private static final ItemStack CUTTER = new ItemStack(Items.STONECUTTER);
    private static final ItemStack ANVIL = new ItemStack(Items.ANVIL);
    private final List<Page> pages;
    private final AnvilLibWindow renderer;
    private List<Choice> choices;
    private Rect2i bounds;
    private int page, offset, rows, rowHeight, screenWidth, screenHeight;

    private RecipeChoicesWindow(List<Page> pages) {
        this.pages = pages;
        choices = pages.getFirst().choices();
        renderer = ModList.get().isLoaded("anvillib_ui") ? new AnvilLibWindow(STAR_START + MAX_ROWS) : null;
    }

    static RecipeChoicesWindow open(CraftNodePayload parent, CraftNodePayload child) {
        var level = Minecraft.getInstance().level;
        if (level == null) return null;
        var pages = RecipeChoices.collect(level, parent, child);
        return pages.isEmpty() ? null : new RecipeChoicesWindow(pages);
    }

    static RecipeChoicesWindow openOutput(CraftNodePayload node) {
        return open(node, null);
    }

    private int entries() { return pages.get(page).entries(); }

    private static int heightOf(Page target) {
        if (target.entries() > 0 && target.choices().getFirst().kind() == Kind.INGREDIENT) return 22;
        return target.choices().stream().anyMatch(c -> c.fluid() != null) ? 32 : 30;
    }

    private void layout(int width, int height) {
        if (bounds != null && width == screenWidth && height == screenHeight) return;
        screenWidth = width;
        screenHeight = height;
        rowHeight = heightOf(pages.get(page));
        int available = height - HEADER - FOOTER - 10;
        int maxBody = 0;
        for (var target : pages) {
            int h = heightOf(target);
            int count = Math.min(Math.min(MAX_ROWS, target.entries()), Math.max(1, available / h));
            maxBody = Math.max(maxBody, count * h);
        }
        rows = Math.min(MAX_ROWS, Math.min(entries(), maxBody / rowHeight));
        if (bounds == null) {
            for (int i = 0; i < entries(); i++)
                if (choices.get(i).current()) offset = Math.max(0, i - rows + 1);
        }
        offset = Math.clamp(offset, 0, entries() - rows);
        int windowWidth = Math.min(302 + STAR_WIDTH + 2, width - 10);
        // Keep the tabs stationary when switching between lists of different lengths.
        bounds = new Rect2i((width - windowWidth) / 2, (available + 10 - maxBody) / 2,
            windowWidth, HEADER + rows * rowHeight + FOOTER);
        if (renderer != null) renderer.layoutFrame(bounds.getX(), bounds.getY(), windowWidth, bounds.getHeight());
    }

    // Up to three tabs fit side by side. Larger sets use previous/next arrows.
    private Rect2i tab(int index) {
        int x = bounds.getX() + 6, y = bounds.getY() + 5, width = bounds.getWidth() - 12;
        if (pages.size() > 3) return new Rect2i(x + (index == 0 ? 0 : width - 20), y, 20, 21);
        int cell = (width + 2) / pages.size();
        return new Rect2i(x + index * cell, y, cell - 2, 21);
    }

    // Input and rendering share the same absolute indices. Actions never scroll out of view.
    private Rect2i row(int index) {
        int x = bounds.getX() + 6, y = bounds.getY() + HEADER, width = bounds.getWidth() - 12;
        if (index < entries()) {
            if (rows < entries()) width -= 7;
            if (!choices.get(index).output().isEmpty()) width -= STAR_WIDTH + 2;
            return new Rect2i(x, y + (index - offset) * rowHeight, width, rowHeight - 2);
        }
        int cell = (width + 3) / (choices.size() - entries());
        return new Rect2i(x + (index - entries()) * cell, y + rows * rowHeight + 3, cell - 3, 21);
    }

    private static Rect2i starButton(Rect2i row) {
        return new Rect2i(row.getX() + row.getWidth() + 2, row.getY(), STAR_WIDTH, row.getHeight());
    }

    private static boolean inside(double x, double y, Rect2i box) {
        return x >= box.getX() && x < box.getX() + box.getWidth()
            && y >= box.getY() && y < box.getY() + box.getHeight();
    }

    private void button(GuiGraphicsExtractor g, int index, Rect2i r, boolean hover, boolean selected) {
        if (renderer != null) {
            renderer.layoutButton(index, r);
            renderer.renderButton(index, g, true, hover, selected);
        } else {
            int x = r.getX(), y = r.getY();
            g.fill(x, y, x + r.getWidth(), y + r.getHeight(), selected ? 0xFFAAA9BA : hover ? 0xFFE4E4E4 : 0xFFCECECE);
            g.outline(x, y, r.getWidth(), r.getHeight(), 0xFF555555);
        }
    }

    void render(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        var mc = Minecraft.getInstance();
        layout(mc.screen.width, mc.screen.height);
        Font font = mc.font;
        g.nextStratum();
        g.fill(0, 0, screenWidth, screenHeight, 0x55000000);
        if (renderer != null) renderer.render(g);
        else g.fill(bounds.getX(), bounds.getY(), bounds.getX() + bounds.getWidth(),
            bounds.getY() + bounds.getHeight(), 0xFFBDBDBD);
        header(g, font, mouseX, mouseY);
        Choice hovered = null;
        Component starHint = null;
        int visible = rows + choices.size() - entries();
        for (int i = 0; i < visible; i++) {
            int index = i < rows ? offset + i : entries() + i - rows;
            var choice = choices.get(index);
            var r = row(index);
            boolean over = inside(mouseX, mouseY, r);
            button(g, i, r, over, choice.selected());
            if (over) hovered = choice;
            if (i >= rows) {
                centered(g, font, r, choice.label().getString(), choice.kind() == Kind.CANCEL ? 0xFF732F28 : INK);
                continue;
            }
            drawChoice(g, font, r, choice);
            if (!choice.output().isEmpty()) {
                var star = starButton(r);
                boolean starred = AutoCraftClient.RECIPES.isDefault(choice.output(), choice.id());
                boolean overStar = inside(mouseX, mouseY, star);
                button(g, STAR_START + i, star, overStar, starred);
                g.blitSprite(RenderPipelines.GUI_TEXTURED, starred ? STAR : STAR_OFF, star.getX() + (STAR_WIDTH - 16) / 2,
                    star.getY() + (star.getHeight() - 16) / 2, 16, 16);
                if (overStar) starHint = text(starred ? "clear_default" : "set_default");
            }
        }
        if (rows < entries()) {
            int x = bounds.getX() + bounds.getWidth() - 10, y = bounds.getY() + HEADER;
            int track = rows * rowHeight - 2, thumb = Math.max(7, track * rows / entries());
            int top = y + (track - thumb) * offset / (entries() - rows);
            g.fill(x, y, x + 4, y + track, 0xFF888888);
            g.fill(x, top, x + 4, top + thumb, 0xFF454545);
        }
        if (starHint != null) {
            g.setTooltipForNextFrame(font, starHint, mouseX, mouseY);
        } else if (hovered != null) {
            tooltip(g, font, hovered, mouseX, mouseY);
        }
        // The recipe picker is drawn in ScreenEvent.Render.Post, after the screen's tooltip pass.
        if (inside(mouseX, mouseY, bounds)) g.extractDeferredElements(mouseX, mouseY, 0);
    }

    private void header(GuiGraphicsExtractor g, Font font, int mx, int my) {
        boolean arrows = pages.size() > 3;
        if (arrows || pages.size() == 1) {
            var current = pages.get(page);
            var line = current.title().getString() + (arrows ? "   " + (page + 1) + "/" + pages.size() : "");
            line = fit(font, line, bounds.getWidth() - (arrows ? 80 : 38));
            int x = bounds.getX() + (bounds.getWidth() - font.width(line) - 21) / 2;
            g.item(current.icon(), x, bounds.getY() + 7);
            g.text(font, line, x + 21, bounds.getY() + 11, INK, false);
            if (!arrows) return;
        }
        for (int i = 0; i < (arrows ? 2 : pages.size()); i++) {
            var r = tab(i);
            boolean over = inside(mx, my, r);
            button(g, MAX_ROWS + 2 + i, r, over, !arrows && page == i);
            if (arrows) centered(g, font, r, i == 0 ? "<" : ">", INK);
            else {
                var target = pages.get(i);
                if (page == i) g.fill(r.getX() + 2, r.getY() + r.getHeight() - 3,
                    r.getX() + r.getWidth() - 2, r.getY() + r.getHeight() - 1, 0xFF635291);
                g.item(target.icon(), r.getX() + 5, r.getY() + 2);
                g.text(font, fit(font, target.title().getString(), r.getWidth() - 29),
                    r.getX() + 24, r.getY() + 6, INK, false);
                if (over) g.setTooltipForNextFrame(font, target.title(), mx, my);
            }
        }
    }

    private static void drawChoice(GuiGraphicsExtractor g, Font font, Rect2i r, Choice choice) {
        int left = r.getX(), right = left + r.getWidth(), mid = r.getY() + r.getHeight() / 2;
        int statusWidth = Math.max(27, font.width(text("current")) + 5);
        int statusX = right - statusWidth - 3;
        if (choice.current() || choice.selected()) {
            var label = text(choice.current() ? "current" : "selected");
            g.text(font, label, statusX + (statusWidth - font.width(label)) / 2, mid - 4, GREEN, false);
        }
        if (choice.kind() == Kind.INGREDIENT) {
            item(g, font, choice.inputs().getFirst().getFirst(), left + 5, mid - 8);
            g.text(font, fit(font, choice.label().getString(), statusX - left - 29), left + 26, mid - 4, INK, false);
            return;
        }

        boolean process = choice.kind() == Kind.PROCESSING;
        boolean cutting = choice.kind() == Kind.CUTTING;
        int color = process ? PURPLE : cutting ? BLUE : GREEN;
        int arrow = statusX - 64;
        int divider = Math.min(left + 106, arrow - 66);
        g.fill(left + 3, r.getY() + 3, left + 5, r.getY() + r.getHeight() - 3, color);
        g.item(process ? ANVIL : cutting ? CUTTER : TABLE, left + 9, mid - 8);
        var title = process ? text("processing") : choice.label();
        int space = divider - left - 32;
        g.text(font, fit(font, title.getString(), space), left + 29, mid - (process ? 10 : 4), color, false);
        if (process) g.text(font, fit(font, choice.label().getString(), space), left + 29, mid + 1, INK, false);
        g.fill(divider, mid - 9, divider + 1, mid + 9, 0x55404040);

        int x = divider + 6;
        int slots = Math.max(1, (arrow - x) / 19);
        int shown = choice.inputs().size() > slots ? slots - 1 : choice.inputs().size();
        int top = mid - (choice.fluid() == null ? 8 : 13);
        long cycle = System.nanoTime() / 1_000_000_000L;
        for (int i = 0; i < shown; i++) {
            var options = choice.inputs().get(i);
            int leftSlot = x + i * 19;
            item(g, font, options.get(Math.floorMod(cycle, options.size())), leftSlot, top);
            if (options.size() > 1) g.fill(leftSlot + 1, top + 16, leftSlot + 15, top + 17, PURPLE);
        }
        if (shown < choice.inputs().size())
            g.text(font, "+" + (choice.inputs().size() - shown), x + shown * 19, top + 4, INK, false);
        if (choice.fluid() != null) g.text(font, fit(font, choice.fluid().getString(), arrow - x),
            x, mid + 3, BLUE, false);
        g.fill(arrow, mid - 1, arrow + 10, mid + 1, 0xFF565656);
        for (int i = 0; i < 4; i++)
            g.fill(arrow + 7 + i, mid - 4 + i, arrow + 8 + i, mid + 4 - i, 0xFF565656);
        g.item(choice.output(), arrow + 16, mid - 8);
        g.text(font, "×" + choice.output().getCount(), arrow + 34, mid - 4, INK, false);
    }

    private static void item(GuiGraphicsExtractor g, Font font, ItemStack stack, int x, int y) {
        g.item(stack, x, y);
        if (stack.getCount() > 1) g.itemDecorations(font, stack, x, y);
    }

    private static String fit(Font font, String label, int width) {
        if (font.width(label) <= width) return label;
        return font.plainSubstrByWidth(label, Math.max(0, width - font.width("…"))) + "…";
    }

    private static void centered(GuiGraphicsExtractor g, Font font, Rect2i r, String label, int color) {
        String line = fit(font, label, r.getWidth() - 6);
        g.text(font, line, r.getX() + (r.getWidth() - font.width(line)) / 2,
            r.getY() + (r.getHeight() - 8) / 2, color, false);
    }

    private void tooltip(GuiGraphicsExtractor g, Font font, Choice choice, int x, int y) {
        if (choice.kind() == Kind.CANCEL) {
            g.setTooltipForNextFrame(font, text("stock_only", pages.get(page).icon().getHoverName()), x, y);
        } else if (choice.kind() == Kind.INGREDIENT) {
            g.setTooltipForNextFrame(font, choice.inputs().getFirst().getFirst(), x, y);
        } else if (!choice.output().isEmpty()) {
            var lines = new ArrayList<Component>();
            lines.add(choice.label().copy().append(" · ").append(withCount(choice.output())));
            for (var options : choice.inputs()) appendSlot(lines, options, font);
            if (choice.fluid() != null) lines.add(choice.fluid().copy().withStyle(ChatFormatting.AQUA));
            g.setTooltipForNextFrame(font, lines, Optional.empty(), x, y);
        }
    }

    private void appendSlot(List<Component> lines, List<ItemStack> options, Font font) {
        var first = options.getFirst();
        if (options.size() == 1) {
            lines.add(withCount(first).withStyle(ChatFormatting.GRAY));
            return;
        }
        boolean sameCount = options.stream().allMatch(stack -> stack.getCount() == first.getCount());
        var label = text("any_of").copy().withStyle(ChatFormatting.LIGHT_PURPLE);
        if (sameCount) label.append(" ×" + first.getCount());
        lines.add(label);
        int limit = Math.min(8, options.size());
        var row = Component.empty();
        int width = Math.min(screenWidth - 36, 218);
        for (int i = 0; i < limit; i++) {
            var stack = options.get(i);
            var name = sameCount ? stack.getHoverName() : withCount(stack);
            if (i > 0) {
                if (font.width(row) + font.width(name) + font.width(" / ") > width) {
                    lines.add(row.withStyle(ChatFormatting.GRAY));
                    row = Component.empty();
                } else row.append(" / ");
            }
            row.append(name);
        }
        if (options.size() > limit) row.append(" +" + (options.size() - limit));
        lines.add(row.withStyle(ChatFormatting.GRAY));
    }

    private static net.minecraft.network.chat.MutableComponent withCount(ItemStack stack) {
        return stack.getHoverName().copy().append(" ×" + stack.getCount());
    }

    boolean click(double x, double y) {
        if (bounds == null || !inside(x, y, bounds)) return true;
        if (pages.size() > 1) {
            boolean arrows = pages.size() > 3;
            for (int i = 0; i < (arrows ? 2 : pages.size()); i++) {
                if (!inside(x, y, tab(i))) continue;
                page = arrows ? Math.floorMod(page + (i == 0 ? -1 : 1), pages.size()) : i;
                choices = pages.get(page).choices();
                offset = 0;
                bounds = null;
                return false;
            }
        }
        for (int i = 0; i < rows + choices.size() - entries(); i++) {
            int index = i < rows ? offset + i : entries() + i - rows;
            var choice = choices.get(index);
            var row = row(index);
            if (!choice.output().isEmpty() && inside(x, y, starButton(row))) {
                AutoCraftClient.toggleDefaultRecipe(choice.output(), choice.id());
                return true;
            }
            if (!inside(x, y, row)) continue;
            AutoCraftClient.selectRecipePreference(pages.get(page).keys(), choice.id());
            return true;
        }
        return false;
    }

    void scroll(double delta) {
        offset = Math.clamp(offset - (int) Math.signum(delta), 0, Math.max(0, entries() - rows));
    }
}

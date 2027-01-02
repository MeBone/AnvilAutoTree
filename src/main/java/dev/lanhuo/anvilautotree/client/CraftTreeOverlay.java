package dev.lanhuo.anvilautotree.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.lanhuo.anvilautotree.net.CraftNodePayload;
import dev.lanhuo.anvilautotree.net.StorageKind;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.fml.ModList;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * 悬浮在任意界面之上的合成树侧边栏。
 *
 * <p>不再替换当前界面，而是在 {@link net.neoforged.neoforge.client.event.ScreenEvent.Render.Post}
 * 中叠加绘制，并在点击/滚轮/拖动事件到达界面之前截获，因此 JEI 的配方界面与终端的容器界面都不会被顶掉。</p>
 *
 * <p>窗口行为对齐桌面窗口：拖标题栏移动、拖四边或四角改尺寸、Ctrl+滚轮缩放树、普通滚轮滚动、
 * 拖动视口平移内容；底部还有一个切换「只看缺失分支」的按钮。</p>
 */
public final class CraftTreeOverlay {
    private static final int NODE = 20;
    private static final int GAP_X = 10;
    private static final int GAP_Y = 14;
    private static final int PADDING = 6;
    private static final int HEADER = 30;
    private static final int FOOTER_GAP = 3;
    private static final int QUANTITY_WIDTH = 36;
    private static final int BUTTON_HEIGHT = 18;
    private static final int SWITCH_AREA_WIDTH = 28;
    private static final int FOOTER = BUTTON_HEIGHT * 2 + FOOTER_GAP + PADDING;
    private static final int CLOSE_WIDTH = 18;
    private static final int CLOSE_HEIGHT = 20;
    private static final int TREE_INSET = 4;
    private static final int VIEW_SIDE = 2;
    private static final int RESIZE_BAND = 5;
    private static final float MIN_SCALE = 0.25F;
    private static final float MIN_AUTOFIT_SCALE = 0.8F;
    private static final float MAX_SCALE = 4.0F;
    private static final float ZOOM_STEP = 1.15F;
    /** 面板被自己的按钮关掉后，继续吞掉原区域输入的时间，用于躲开双击的第二下。 */
    private static final long IGNORE_INPUT_MS = 180L;

    private static final int SILVER = 0xFFC6C6C6;
    private static final int LIGHT_EDGE = 0xFFF5F5F5;
    private static final int DARK_EDGE = 0xFF555555;
    private static final int OUTLINE = 0xFF151515;
    private static final int INK = 0xFF282833;
    private static final int BORDER_CRAFT = 0xFF8E560D;
    private static final int BORDER_SATISFIED = 0xFF316641;
    private static final int BORDER_MISSING = 0xFF9D2B35;
    private static final int PROCESS_LINE = 0xFF9D55D8;
    private static final Identifier SLOT = Identifier.fromNamespaceAndPath(
        "anvilcraft", "textures/gui/jei/slot_default.png"
    );
    private static final Identifier CLOSE = Identifier.fromNamespaceAndPath(
        "anvilcraft", "textures/gui/misc/storage_station/cancel.png"
    );
    private static final Identifier HYPERDIMENSION_ICON = Identifier.fromNamespaceAndPath(
        "anvilcraft", "hyperdimension_terminal"
    );
    private static final Identifier SHULKER_ICON = Identifier.fromNamespaceAndPath("anvilcraft", "shulker_container");
    private static final int SCROLL_BAR_THICKNESS = 5;
    /** 滚动条的点击/拖动判定带宽，比画出来的条更宽，方便抓。 */
    private static final int SCROLL_BAR_HIT = 7;

    private record Theme(String title, int frame, int header, int headerLight, int headerDark, int viewport, int hover) {
    }

    private static final Theme HYPERDIMENSION = new Theme(
        "anvilautotree.gui.title.hyperdimension", SILVER, 0xFFA8A9CD, 0xFFDADBF0, 0xFF737495, 0xFFAAAAAA, 0xFFB9BAE2
    );
    private static final Theme SHULKER = new Theme(
        "anvilautotree.gui.title.shulker", 0xFFC9B7CB, 0xFFD0A5CB, 0xFFF1D7EC, 0xFF8D6287, 0xFFB09CAF, 0xFFE0B7DB
    );
    private static final Identifier CRATE_ICON = Identifier.fromNamespaceAndPath("anvilcraft", "large_crate");
    private static final Theme CRATE = new Theme(
        "anvilautotree.gui.title.crate", 0xFFCFB595, 0xFFD8AD77, 0xFFF1D3AA, 0xFF8A603B, 0xFFAD9478, 0xFFE9C18C
    );
    private static final Theme SMALL_CRATE = new Theme(
        "anvilautotree.gui.title.small_crate", CRATE.frame(), CRATE.header(),
            CRATE.headerLight(), CRATE.headerDark(), CRATE.viewport(), CRATE.hover()
    );
    private static final Theme ADDON_CRATE = new Theme(
        "anvilautotree.gui.title.addon_crate", 0xFFACC5C2, 0xFF85C4BD, 0xFFC0E6DF, 0xFF416C6B, 0xFF91A9A8, 0xFFA5DCD3
    );
    private Theme theme = HYPERDIMENSION;
    private boolean structurePacking;
    private boolean processing;
    private boolean golemDelegation = true;
    private boolean golemAvailable;
    private boolean smithing;
    private boolean pickBlock;
    private ItemStack sourceIcon = ItemStack.EMPTY;

    private CrateSkin crateSkin;

    void setSourceIcon(ItemStack icon, net.minecraft.world.inventory.AbstractContainerMenu menu, boolean rod) {
        sourceIcon = icon;
        crateSkin = !rod && storageKind == StorageKind.ADDON_CRATE ? CraftTreeIcons.skin(menu, icon) : null;
    }

    private boolean rodOrder;
    private long rodGap;
    private StorageKind storageKind = StorageKind.HYPERDIMENSION;
    private boolean outputToStorage = true;
    private boolean inventoryAllowed;

    private boolean visible;
    private List<CraftNodePayload> nodes = List.of();
    private Consumer<Boolean> onConfirm = ignored -> {
    };
    private Runnable onCancel = () -> {
    };
    private Component status;
    private int focusedShortage = -1;
    private int quantity = 1;
    private EditBox quantityInput;
    private boolean validQuantityInput = true;
    private IntConsumer onQuantityChanged = ignored -> {};
    private boolean confirmEnabled = true;
    private boolean planning;
    /** 已经点过「开始合成」、正在等服务端回执，避免连点发出多次合成请求。 */
    private boolean busy;

    private AnvilLibWindow windowChrome;
    private Footer footer;
    private int panelX;
    private int panelY;
    private int panelWidth;
    private int panelHeight;
    private int requestedWidth;
    private int requestedHeight;
    private int requestedX;
    private int requestedY;

    private float scale = 1.0F;
    private float zoom = 1.0F;
    private double scrollX;
    private double scrollY;
    private ScrollAxis xAxis;
    private ScrollAxis yAxis;
    private boolean onlyMissing;

    private Map<Integer, List<Integer>> children = Map.of();
    private Map<Integer, int[]> positions = Map.of();
    private Map<Integer, Integer> widths = Map.of();
    private final Map<Identifier, Boolean> processingRecipes = new HashMap<>();
    private java.util.Set<Integer> reversibleEdges = java.util.Set.of();
    private record CycleLink(int source, int target, int leaf) {}
    private List<CycleLink> cycleLinks = List.of();
    private int cycleRouteX;
    private double visibleTreeLeft;
    private double visibleTreeTop;
    private double visibleTreeRight;
    private double visibleTreeBottom;
    private int root = -1;
    private int contentWidth;
    private int contentHeight;
    private RecipeChoicesWindow recipeChoices;
    private int lastOriginX;
    private int lastOriginY;

    private boolean draggingPanel;
    private boolean draggingContent;
    private boolean draggingScrollX;
    private boolean draggingScrollY;
    /** 拖动滚动条时的鼠标起点与对应滚动量。 */
    private double scrollDragAnchor;
    private double scrollDragStart;
    private boolean pressConsumed;
    private boolean resizing;
    private int resizeMask;
    /**
     * 面板内的按钮关掉面板后，短暂吞掉输入（毫秒时间戳）。
     *
     * <p>否则双击「开始合成」的第二下会穿透到下层终端界面，意外抓起物品。</p>
     */
    private long ignoreInputBefore;
    private double dragAnchorX;
    private double dragAnchorY;
    private int dragPanelX;
    private int dragPanelY;
    private double dragScrollX;
    private double dragScrollY;
    private int resizeStartX;
    private int resizeStartY;
    private int resizeStartWidth;
    private int resizeStartHeight;

    public static final CraftTreeOverlay LIVE = new CraftTreeOverlay(false);
    private final boolean layoutPreview;

    CraftTreeOverlay(boolean layoutPreview) {
        this.layoutPreview = layoutPreview;
    }

    /**
     * 显示面板。
     *
     * @param payloads       扁平化的合成树节点
     * @param status         面板底部要显示的提示（规划失败的原因等），可为 null
     * @param canConfirm     是否允许点「开始合成」
     */
    public void show(
        List<CraftNodePayload> payloads, Component status, boolean canConfirm, StorageKind kind, int quantity,
        IntConsumer changeQuantity, Consumer<Boolean> confirm, Runnable cancel
    ) {
        structurePacking = false;
        processing = false;
        golemAvailable = false;
        golemDelegation = false;
        smithing = false;
        pickBlock = false;
        rodOrder = false;
        storageKind = kind;
        onQuantityChanged = changeQuantity;
        onConfirm = confirm;
        onCancel = cancel;
        busy = false;
        visible = true;
        zoom = 1.0F;
        scrollX = 0.0D;
        scrollY = 0.0D;
        draggingPanel = false;
        draggingContent = false;
        draggingScrollX = false;
        draggingScrollY = false;
        resizing = false;
        resizeMask = 0;
        pressConsumed = false;
        ignoreInputBefore = 0L;
        // The player controls the filter. Refreshing stock must not hide processing inputs.
        onlyMissing = false;
        initQuantityInput(quantity);
        updatePlan(payloads, status, canConfirm, kind, quantity);
        setBounds(AutoCraftClientConfig.currentLayout());
        centerRoot();
    }

    private void initQuantityInput(int initialValue) {
        footer = null;
        quantityInput = new EditBox(Minecraft.getInstance().font, 0, 0, QUANTITY_WIDTH, BUTTON_HEIGHT,
            Component.translatable("anvilautotree.gui.quantity_label")) {
            @Override
            public void insertText(String text) {
                if (text.chars().allMatch(c -> c >= '0' && c <= '9')) super.insertText(text);
            }
        };
        quantityInput.setMaxLength(4);
        quantityInput.setValue(Integer.toString(initialValue));
        quantityInput.setEditable(!layoutPreview);
        validQuantityInput = true;
        quantityInput.setResponder(value -> {
            int number = value.isEmpty() || !value.chars().allMatch(c -> c >= '0' && c <= '9')
                ? 0 : Integer.parseInt(value);
            validQuantityInput = number >= 1 && number <= storageKind.maxOrderQuantity();
            quantityInput.setTextColor(validQuantityInput ? 0xFFECECF4 : 0xFFFF8989);
            if (validQuantityInput && number != quantity) {
                onQuantityChanged.accept(number);
            }
        });
    }

    boolean canRefresh() {
        return active() && !layoutPreview && !planning && recipeChoices == null && !editingQuantity();
    }

    private boolean sameTree(List<CraftNodePayload> other) {
        if (other.size() != nodes.size()) return false;
        for (int i = 0; i < nodes.size(); i++) {
            var a = nodes.get(i);
            var b = other.get(i);
            if (a.parent() != b.parent() || a.required() != b.required() || a.stored() != b.stored()
                || a.crafts() != b.crafts() || a.missing() != b.missing() || !a.recipeId().equals(b.recipeId())
                || !ItemStack.matches(a.stack(), b.stack())) return false;
        }
        return true;
    }

    public void updatePlan(List<CraftNodePayload> payloads, Component message, boolean canConfirm, StorageKind kind, int quantity) {
        message = withoutCycleStatus(message);
        if (!planning && root >= 0 && storageKind == kind && this.quantity == quantity
            && confirmEnabled == canConfirm && java.util.Objects.equals(status, message) && sameTree(payloads)) return;
        focusedShortage = -1;
        nodes = List.copyOf(payloads);
        status = message;
        planning = false;
        confirmEnabled = canConfirm;
        storageKind = kind;
        theme = switch (kind) {
            case HYPERDIMENSION -> HYPERDIMENSION;
            case SHULKER -> SHULKER;
            case LARGE_CRATE -> CRATE;
            case CRATE -> SMALL_CRATE;
            case ADDON_CRATE -> ADDON_CRATE;
        };
        quantityInput.setEditable(!layoutPreview && kind.supportsBatch());
        this.quantity = quantity;
        rebuild();
    }

    private static Component withoutCycleStatus(Component message) {
        if (message == null) return null;
        boolean cycle = message.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents text
            && text.getKey().equals("anvilautotree.error.cycle");
        var filtered = cycle ? Component.empty() : message.copy();
        filtered.getSiblings().clear();
        Component separator = null;
        for (var sibling : message.getSiblings()) {
            var retained = withoutCycleStatus(sibling);
            String text = retained.getString();
            if (text.equals("\n") || text.equals("；") || text.equals(";")) {
                separator = retained;
                continue;
            }
            if (text.isBlank()) continue;
            if (separator != null && !filtered.getString().isBlank()) filtered.append(separator);
            filtered.append(retained);
            separator = null;
        }
        return filtered;
    }

    void setRodOrder(List<CraftNodePayload> tree) {
        rodOrder = true;
        rodGap = tree.isEmpty() ? 0 : tree.getFirst().required();
        quantityInput.setFocused(false);
        quantityInput.setEditable(false);
    }

    void setDelivery(boolean structurePacking, boolean pickBlock, boolean processing, boolean smithing) {
        this.processing = processing;
        this.smithing = smithing;
        this.structurePacking = structurePacking;
        this.pickBlock = pickBlock;
    }

    void setGolemDelegation(boolean enabled, boolean available) {
        this.golemDelegation = enabled;
        this.golemAvailable = available;
    }

    public void markPlanning(int quantity) {
        this.quantity = quantity;
        focusedShortage = -1;
        confirmEnabled = false;
        planning = true;
        status = Component.translatable("anvilautotree.status.planning");
    }

    public boolean confirmFromKey() {
        if (!active() || layoutPreview) {
            return false;
        }
        if (recipeChoices == null) tryConfirm(false);
        return true;
    }

    boolean recipeChoicesKeyPressed(int key) {
        if (recipeChoices == null || !active()) return false;
        if (key == InputConstants.KEY_ESCAPE) recipeChoices = null;
        return true;
    }

    boolean treeShortcut(int key) {
        if (layoutPreview || !active() || recipeChoices != null || editingQuantity()) return false;
        switch (key) {
            case InputConstants.KEY_F5 -> {
                if (!planning) AutoCraftClient.refreshPlan();
            }
            case InputConstants.KEY_HOME -> {
                zoom = 1.0F;
                focusedShortage = -1;
                scrollY = 0.0D;
                ensurePlaced();
                centerRoot();
            }
            default -> { return false; }
        }
        return true;
    }

    public boolean quantityKeyPressed(net.minecraft.client.input.KeyEvent event) {
        int key = event.key();
        if (!editingQuantity()) {
            return false;
        }
        switch (key) {
            case InputConstants.KEY_ESCAPE -> finishQuantityEdit();
            case InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> {
                if (validQuantityInput) {
                    finishQuantityEdit();
                }
            }
            case InputConstants.KEY_SPACE -> {
                if (validQuantityInput) {
                    finishQuantityEdit();
                    tryConfirm(false);
                }
            }
            default -> quantityInput.keyPressed(event);
        }
        return true;
    }

    public boolean quantityCharTyped(int character) {
        if (!editingQuantity()) {
            return false;
        }
        quantityInput.charTyped(new net.minecraft.client.input.CharacterEvent(character));
        return true;
    }

    private boolean editingQuantity() {
        return active() && !layoutPreview && quantityInput.isFocused();
    }

    private void finishQuantityEdit() {
        quantityInput.setFocused(false);
        if (!validQuantityInput) {
            quantityInput.setValue(Integer.toString(quantity));
        }
    }

    Rect2i requestedBounds() {
        return new Rect2i(requestedX, requestedY, requestedWidth, requestedHeight);
    }

    void setBounds(Rect2i bounds) {
        requestedX = bounds.getX();
        requestedY = bounds.getY();
        requestedWidth = bounds.getWidth();
        requestedHeight = bounds.getHeight();
        ensurePlaced();
    }

    public void hide() {
        visible = false;
        sourceIcon = ItemStack.EMPTY;
        crateSkin = null;
        recipeChoices = null;
        quantityInput = null;
        nodes = List.of();
        status = null;
        confirmEnabled = true;
        busy = false;
        draggingPanel = false;
        draggingContent = false;
        draggingScrollX = false;
        draggingScrollY = false;
        resizing = false;
        resizeMask = 0;
        children = Map.of();
        positions = Map.of();
        widths = Map.of();
        root = -1;
        contentWidth = 0;
        contentHeight = 0;
    }

    public boolean isVisible() {
        return visible;
    }

    /**
     * 供 JEI 的容器界面处理器上报占位区域，让 JEI 自己把配方/材料列表挪开。
     */
    public List<Rect2i> extraAreas() {
        if (!active()) {
            return List.of();
        }
        ensurePlaced();
        return List.of(new Rect2i(panelX, panelY, panelWidth, panelHeight));
    }

    /**
     * 在界面绘制完成之后叠加绘制面板。
     */
    public void render(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        if (!active()) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        Font font = minecraft.font;
        ensurePlaced();

        int viewX = panelX + PADDING;
        int viewY = panelY + HEADER;
        int viewWidth = panelWidth - PADDING * 2;
        List<FormattedCharSequence> statusLines = statusLines(font);
        int viewHeight = viewHeight(statusLines.size());

        graphics.nextStratum();
        renderPanelFrame(graphics);
        renderViewportFrame(graphics, viewX, viewY, viewWidth, viewHeight);

        if (root < 0) {
            // 有失败原因时底部已经在显示原因，视口里不再重复一句「没有步骤」。
            if (statusLines.isEmpty()) {
                Component empty = Component.translatable(
                    onlyMissing ? "anvilautotree.gui.no_missing" : "anvilautotree.gui.empty"
                );
                graphics.enableScissor(viewX + VIEW_SIDE, viewY, viewX + viewWidth - VIEW_SIDE, viewY + viewHeight);
                drawCenteredLabel(graphics, font, empty, viewX, viewY + viewHeight / 2 - 4, viewWidth, INK);
                graphics.disableScissor();
            }
        } else {
            renderTree(graphics);
        }

        // Item models and text are extracted separately. Finish every tree layer
        // before restoring the themed frame in the window's own border bands.
        graphics.nextStratum();
        renderWindowMargins(graphics, viewX, viewY, viewWidth, viewHeight);
        int closeX = closeX();
        if (crateSkin != null) {
            crateSkin.draw(graphics, CrateSkin.Part.HEADER, viewX, panelY + PADDING, closeX - viewX - 3, CLOSE_HEIGHT);
        } else bevel(graphics, viewX, panelY + PADDING, closeX - viewX - 3, CLOSE_HEIGHT,
            theme.header(), theme.headerLight(), theme.headerDark());
        ItemStack storageIcon = !sourceIcon.isEmpty() ? sourceIcon : (switch (storageKind) {
            case HYPERDIMENSION -> BuiltInRegistries.ITEM.getOptional(HYPERDIMENSION_ICON).orElse(Items.ENDER_EYE);
            case SHULKER -> BuiltInRegistries.ITEM.getOptional(SHULKER_ICON).orElse(Items.SHULKER_SHELL);
            case LARGE_CRATE -> BuiltInRegistries.ITEM.getOptional(CRATE_ICON).orElse(Items.BARREL);
            case CRATE, ADDON_CRATE -> dev.dubhe.anvilcraft.init.block.ModBlocks.CRATE.get().asItem();
        }).getDefaultInstance();
        graphics.item(storageIcon, viewX + 4, panelY + 8);
        int titleX = viewX + 23;
        String title = fitLabel(font, Component.translatable(rodOrder ? "anvilautotree.rod.title" : theme.title()), closeX - titleX - 7);
        graphics.text(font, title, titleX, panelY + 12, INK, false);
        boolean closeHovered = inRect(mouseX, mouseY, closeX, panelY + PADDING, CLOSE_WIDTH, CLOSE_HEIGHT);
        if (minecraft.getResourceManager().getResource(CLOSE).isPresent()) {
            graphics.blit(RenderPipelines.GUI_TEXTURED, CLOSE, closeX, panelY + PADDING, 0,
                closeHovered ? CLOSE_HEIGHT : 0, CLOSE_WIDTH, CLOSE_HEIGHT, 18, 40);
        } else {
            bevel(graphics, closeX, panelY + PADDING, CLOSE_WIDTH, CLOSE_HEIGHT,
                closeHovered ? theme.hover() : SILVER, LIGHT_EDGE, DARK_EDGE);
            drawCenteredLabel(graphics, font, Component.literal("×"), closeX, panelY + 12, CLOSE_WIDTH, INK);
        }
        int statusY = viewY + viewHeight + 5;
        for (int index = 0; index < statusLines.size(); index++) {
            graphics.text(font, statusLines.get(index), viewX, statusY + index * 10,
                planning ? INK : BORDER_MISSING, false);
        }
        if (status != null && !planning && inRect(mouseX, mouseY,
            viewX, statusY, viewWidth, statusLines.size() * 10)
            && font.split(status, Math.max(40, viewWidth)).size() > statusLines.size()) {
            graphics.setTooltipForNextFrame(font, status, mouseX, mouseY);
        }

        renderFooter(graphics, font, mouseX, mouseY);
        renderResizeGrip(graphics);
        if (root >= 0 && recipeChoices == null) {
            renderTooltip(graphics, font, mouseX, mouseY);
        }
        if (recipeChoices != null) recipeChoices.render(graphics, mouseX, mouseY);
    }

    private void renderPanelFrame(GuiGraphicsExtractor graphics) {
        if (crateSkin != null) {
            crateSkin.draw(graphics, CrateSkin.Part.FRAME, panelX, panelY, panelWidth, panelHeight);
        } else if (windowChrome != null) {
            windowChrome.render(graphics);
        } else {
            graphics.fill(panelX + 2, panelY + 2, panelX + panelWidth + 2, panelY + panelHeight + 2, 0x66000000);
            bevel(graphics, panelX, panelY, panelWidth, panelHeight, theme.frame(), LIGHT_EDGE, DARK_EDGE);
        }
    }

    private void renderViewportFrame(GuiGraphicsExtractor graphics, int x, int y, int width, int height) {
        if (crateSkin != null) {
            crateSkin.draw(graphics, CrateSkin.Part.VIEW, x, y - 2, width, height + 4);
        } else {
            bevel(graphics, x, y - 2, width, height + 4, theme.viewport(), DARK_EDGE, LIGHT_EDGE);
        }
    }

    private void renderWindowMargins(GuiGraphicsExtractor graphics, int viewX, int viewY,
                                     int viewWidth, int viewHeight) {
        int right = panelX + panelWidth;
        int bottom = panelY + panelHeight;
        int[][] bands = {
            {panelX, panelY, right, viewY},
            {panelX, viewY + viewHeight, right, bottom},
            {panelX, viewY, viewX + VIEW_SIDE, viewY + viewHeight},
            {viewX + viewWidth - VIEW_SIDE, viewY, right, viewY + viewHeight}
        };
        for (var band : bands) {
            if (band[0] >= band[2] || band[1] >= band[3]) continue;
            graphics.enableScissor(band[0], band[1], band[2], band[3]);
            try {
                renderPanelFrame(graphics);
                renderViewportFrame(graphics, viewX, viewY, viewWidth, viewHeight);
            } finally {
                graphics.disableScissor();
            }
        }
    }

    /**
     * 右下角画三道斜线，提示这里可以拖动改变窗口尺寸。
     */
    private void renderResizeGrip(GuiGraphicsExtractor graphics) {
        int right = panelX + panelWidth - 2;
        int bottom = panelY + panelHeight - 3;
        for (int length = 2; length <= 6; length += 2) {
            int y = bottom - (6 - length);
            graphics.fill(right - length, y, right, y + 1, DARK_EDGE);
        }
    }

    private static void bevel(GuiGraphicsExtractor graphics, int x, int y, int width, int height, int fill, int top, int bottom) {
        graphics.fill(x, y, x + width, y + height, OUTLINE);
        graphics.fill(x + 1, y + 1, x + width - 1, y + height - 1, top);
        graphics.fill(x + 2, y + 2, x + width - 1, y + height - 1, bottom);
        graphics.fill(x + 2, y + 2, x + width - 2, y + height - 2, fill);
    }

    private void renderLegend(GuiGraphicsExtractor graphics, Font font, Rect2i bounds) {
        int x = bounds.getX();
        int y = bounds.getY() + 5;
        int step = Math.min(50, bounds.getWidth() / 3);
        drawLegendEntry(graphics, font, "anvilautotree.gui.legend_stored", x, y, step, BORDER_SATISFIED);
        drawLegendEntry(graphics, font, "anvilautotree.gui.legend_craft", x + step, y, step, BORDER_CRAFT);
        drawLegendEntry(graphics, font, "anvilautotree.gui.legend_missing", x + step * 2, y, step, BORDER_MISSING);
    }

    private static void drawLegendEntry(GuiGraphicsExtractor graphics, Font font, String key, int x, int y, int width, int color) {
        graphics.fill(x, y + 1, x + 6, y + 7, color);
        graphics.text(font, fitLabel(font, Component.translatable(key), width - 10), x + 8, y, INK, false);
    }

    private int closeX() {
        return panelX + panelWidth - PADDING - CLOSE_WIDTH;
    }

    /**
     * 提示文字按面板宽度折行，最多三行，避免把视口挤没。
     */
    private List<FormattedCharSequence> statusLines(Font font) {
        if (status == null) {
            return List.of();
        }
        List<FormattedCharSequence> lines = font.split(status, Math.max(40, panelWidth - PADDING * 2));
        int maxLines = clampInt((viewHeight(0) - 28) / 10, 1, 3);
        return lines.subList(0, Math.min(lines.size(), maxLines));
    }

    private static boolean isJeiScreen(Screen screen) {
        String name = screen.getClass().getName();
        return name.startsWith("mezz.jei.");
    }

    /**
     * 面板是否应当参与绘制与输入：只有存在当前界面、且当前界面不是 JEI 自己的界面时才生效。
     *
     * <p>JEI 的配方界面是全屏内容，盖在上面会挡住配方；JEI 在容器界面上的材料列表则通过
     * {@link #extraAreas()} 自行让位。</p>
     */
    private boolean active() {
        if (!visible) {
            return false;
        }
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft.screen != null && !isJeiScreen(minecraft.screen);
    }

    private void renderTree(GuiGraphicsExtractor graphics) {
        scrollX = xAxis.limit(scrollX);
        scrollY = yAxis.limit(scrollY);
        int originX = xAxis.origin(scrollX);
        int originY = yAxis.origin(scrollY);
        lastOriginX = originX;
        lastOriginY = originY;
        visibleTreeLeft = (xAxis.start - originX) / (double) scale;
        visibleTreeTop = (yAxis.start - originY) / (double) scale;
        visibleTreeRight = (xAxis.end() - originX) / (double) scale;
        visibleTreeBottom = (yAxis.end() - originY) / (double) scale;

        graphics.enableScissor(xAxis.start, yAxis.start, xAxis.end(), yAxis.end());
        graphics.pose().pushMatrix();
        graphics.pose().translate((float) originX, (float) originY);
        graphics.pose().scale(scale, scale);
        renderLines(graphics);
        boolean hasSlotTexture = Minecraft.getInstance().getResourceManager().getResource(SLOT).isPresent();
        for (int index = 0; index < nodes.size(); index++) {
            int[] pos = positions.get(index);
            if (!outsideView(pos)) renderNode(graphics, index, pos, hasSlotTexture);
        }
        graphics.pose().popMatrix();
        graphics.nextStratum();
        renderCounts(graphics, originX, originY);
        graphics.disableScissor();
        graphics.nextStratum();
        renderScrollBars(graphics);
    }

    private void renderLines(GuiGraphicsExtractor graphics) {
        int thickness = (int) Math.ceil(1.0F / scale);
        for (Map.Entry<Integer, List<Integer>> entry : children.entrySet()) {
            int[] parent = positions.get(entry.getKey());
            if (parent == null) {
                continue;
            }
            int color = processingNode(nodes.get(entry.getKey())) ? PROCESS_LINE : DARK_EDGE;
            for (int child : entry.getValue()) {
                int[] childPos = positions.get(child);
                if (childPos == null) {
                    continue;
                }
                int startX = parent[0] + NODE / 2;
                int startY = parent[1] + NODE;
                int endX = childPos[0] + NODE / 2;
                int endY = childPos[1];
                int midY = (startY + endY) / 2;
                renderSegment(graphics, startX, startY, startX, midY, thickness, color);
                if (endX != startX) {
                    renderSegment(graphics, startX, midY, endX, midY, thickness, color);
                }
                renderSegment(graphics, endX, midY, endX, endY, thickness, color);
                if (reversibleEdges.contains(child)) {
                    renderSegment(graphics, startX + 3, startY, startX + 3, midY + 3, thickness, color);
                    renderSegment(graphics, startX + 3, midY + 3, endX + 3, midY + 3, thickness, color);
                    renderSegment(graphics, endX + 3, midY + 3, endX + 3, endY, thickness, color);
                    renderVerticalArrow(graphics, startX + 3, startY + 3, -1, thickness, color);
                    renderVerticalArrow(graphics, endX, endY - 3, 1, thickness, color);
                }
            }
        }
        for (int index = 0; index < cycleLinks.size(); index++) {
            var link = cycleLinks.get(index);
            int color = processingNode(nodes.get(link.source())) ? PROCESS_LINE : DARK_EDGE;
            for (int rail = 0; rail < 2; rail++) {
                int[][] points = cyclePoints(link, index, rail);
                for (int point = 1; point < points.length; point++) {
                    renderSegment(graphics, points[point - 1][0], points[point - 1][1],
                        points[point][0], points[point][1], thickness, color);
                }
                int arrowY = (points[2][1] + points[3][1]) / 2;
                renderVerticalArrow(graphics, points[2][0], arrowY, rail == 0 ? -1 : 1, thickness, color);
            }
        }
    }

    private void renderSegment(GuiGraphicsExtractor graphics, int x1, int y1, int x2, int y2,
                               int thickness, int color) {
        int left = Math.min(x1, x2);
        int top = Math.min(y1, y2);
        int right = Math.max(x1, x2) + thickness;
        int bottom = Math.max(y1, y2) + thickness;
        if (right <= visibleTreeLeft || left >= visibleTreeRight
            || bottom <= visibleTreeTop || top >= visibleTreeBottom) return;
        graphics.fill(left, top, right, bottom, color);
    }

    private void renderVerticalArrow(GuiGraphicsExtractor graphics, int x, int y, int direction,
                                     int thickness, int color) {
        for (int step = 0; step < 3; step++) {
            int arrowY = y - direction * step;
            renderSegment(graphics, x - step, arrowY, x + step, arrowY, thickness, color);
        }
    }

    private int[][] cyclePoints(CycleLink link, int lane, int rail) {
        int[] source = positions.get(link.source());
        int[] target = positions.get(link.target());
        int offset = rail * 4;
        int sourceX = source[0] + NODE - 6 + offset;
        int targetX = target[0] + NODE - 6 + offset;
        int sourceGap = source[1] + NODE + GAP_Y / 2 - 2 + offset;
        int targetGap = target[1] - GAP_Y / 2 - 2 + offset;
        int outsideX = cycleRouteX + lane * 10 + offset;
        return new int[][] {
            {sourceX, source[1] + NODE}, {sourceX, sourceGap},
            {outsideX, sourceGap}, {outsideX, targetGap},
            {targetX, targetGap}, {targetX, target[1]}
        };
    }

    private boolean processingNode(CraftNodePayload node) {
        var level = Minecraft.getInstance().level;
        if (level == null || node.recipeId().isEmpty()) return false;
        var id = node.recipeId().get();
        return processingRecipes.computeIfAbsent(id, recipeId -> {
            if (dev.lanhuo.anvilautotree.craft.StandaloneProcessingProvider.INSTANCE.byId(level, recipeId).isPresent()) return true;
            var manager = dev.dubhe.anvilcraft.recipe.sync.RecipesRecord.getRecipes(level);
            net.minecraft.world.item.crafting.RecipeHolder<?> recipe = manager == null ? null
                : manager.byKey(dev.lanhuo.anvilautotree.craft.RecipeData.key(recipeId));
            return recipe != null && dev.lanhuo.anvilautotree.api.ProcessingIntegration.supports(recipe.value(), level);
        });
    }

    private boolean outsideView(int[] pos) {
        return pos == null || pos[0] >= visibleTreeRight || pos[1] >= visibleTreeBottom
            || pos[0] + NODE <= visibleTreeLeft || pos[1] + NODE <= visibleTreeTop;
    }

    private void renderNode(GuiGraphicsExtractor graphics, int index, int[] position, boolean hasSlotTexture) {
        CraftNodePayload node = nodes.get(index);
        if (index == focusedShortage) {
            graphics.outline(position[0] - 1, position[1] - 1, NODE + 2, NODE + 2, 0xFFFFDF50);
        }
        graphics.outline(position[0], position[1], NODE, NODE, index == focusedShortage ? 0xFFFFDF50 : borderColor(node));
        if (crateSkin != null) {
            crateSkin.draw(graphics, CrateSkin.Part.SLOT, position[0] + 1, position[1] + 1, 18, 18);
        } else if (hasSlotTexture) {
            graphics.blit(RenderPipelines.GUI_TEXTURED, SLOT, position[0] + 1, position[1] + 1, 0, 0, 18, 18, 18, 18);
        } else {
            bevel(graphics, position[0] + 1, position[1] + 1, 18, 18, 0xFF8B8B8B, DARK_EDGE, LIGHT_EDGE);
        }
        graphics.item(node.stack(), position[0] + 2, position[1] + 2);
    }

    private void renderCounts(GuiGraphicsExtractor graphics, int originX, int originY) {
        Font font = Minecraft.getInstance().font;
        graphics.pose().pushMatrix();
        // Item models write depth. Draw the count in front of them, like a slot decoration.
        graphics.pose().translate((float) originX, (float) originY);
        graphics.pose().scale(scale, scale);
        for (int index = 0; index < nodes.size(); index++) {
            int[] position = positions.get(index);
            if (outsideView(position)) continue;
            String label = Long.toString(nodes.get(index).required());
            int width = font.width(label);
            float textScale = Math.min(1.0F, (NODE - 2) / (float) width);
            graphics.pose().pushMatrix();
            graphics.pose().translate(position[0] + NODE - 1, position[1] + NODE - 1);
            graphics.pose().scale(textScale, textScale);
            graphics.text(font, label, -width, -8, 0xFFFFFFFF, true);
            graphics.pose().popMatrix();
        }
        graphics.pose().popMatrix();
    }

    private static int borderColor(CraftNodePayload node) {
        if (isMissing(node)) {
            return BORDER_MISSING;
        }
        return node.crafts() > 0 ? BORDER_CRAFT : BORDER_SATISFIED;
    }

    /**
     * 红框节点：缺口无法由合成补齐（没有配方或自循环）。规划失败时这些节点就是缺失的物品。
     */
    private static boolean isMissing(CraftNodePayload node) {
        return node.missing();
    }

    private void renderTooltip(GuiGraphicsExtractor graphics, Font font, int mouseX, int mouseY) {
        if (!insideTree(mouseX, mouseY)) return;
        int hovered = nodeAt(mouseX, mouseY);
        if (hovered < 0) {
            return;
        }
        CraftNodePayload node = nodes.get(hovered);
        List<Component> lines = new ArrayList<>();
        lines.add(node.stack().getHoverName());
        if (AutoCraftClient.RECIPES.cancelled(node.stack()))
            lines.add(Component.translatable("anvilautotree.alternatives.cancelled").copy()
                .withStyle(net.minecraft.ChatFormatting.GOLD));
        if (processingNode(node)) {
            lines.add(dev.lanhuo.anvilautotree.craft.RecipeData.processName(
                Minecraft.getInstance().level, node.recipeId().orElseThrow()).copy().withStyle(net.minecraft.ChatFormatting.LIGHT_PURPLE));
        }
        lines.add(Component.translatable("anvilautotree.gui.node_required", node.required()));
        lines.add(Component.translatable("anvilautotree.gui.node_stored", node.stored()));
        if (isMissing(node) && hovered != root) {
            lines.add(Component.translatable("anvilautotree.gui.node_missing", Math.max(0L, node.required() - node.stored())));
        } else if (!isMissing(node) && node.crafts() > 0) {
            lines.add(Component.translatable("anvilautotree.gui.node_crafts", node.crafts()));
        }
        graphics.setTooltipForNextFrame(font, lines, Optional.empty(), mouseX, mouseY);
    }

    public ItemStack itemAt(double mouseX, double mouseY) {
        if (layoutPreview || !active() || recipeChoices != null || editingQuantity() || root < 0) {
            return ItemStack.EMPTY;
        }
        if (!insideTree(mouseX, mouseY)) {
            return ItemStack.EMPTY;
        }
        int node = nodeAt(mouseX, mouseY);
        return node < 0 ? ItemStack.EMPTY : nodes.get(node).stack().copy();
    }

    private boolean openRecipeChoices(double mouseX, double mouseY) {
        int node = nodeAt(mouseX, mouseY);
        if (node >= 0) {
            // A shared batch may have no additional input branch here.
            var selected = nodes.get(node);
            if (AutoCraftClient.RECIPES.cancelled(selected.stack())
                    || !children.containsKey(node) && selected.crafts() > 0 && selected.recipeId().isPresent()) {
                recipeChoices = RecipeChoicesWindow.openOutput(selected);
                return recipeChoices != null;
            }
            return false;
        }
        double x = (mouseX - lastOriginX) / scale;
        double y = (mouseY - lastOriginY) / scale;
        // The connection is rendered as a one-pixel line. Keep its hit target
        // comfortably clickable at every zoom level, including when zoomed out.
        double tolerance = 7.0 / scale;
        // Try the individual child stems before shared horizontal branches.
        for (boolean shared : new boolean[]{false, true}) {
            for (var entry : children.entrySet()) {
                int[] parent = positions.get(entry.getKey());
                if (parent == null) continue;
                int startX = parent[0] + NODE / 2;
                int startY = parent[1] + NODE;
                for (int child : entry.getValue()) {
                    int[] end = positions.get(child);
                    if (end == null) continue;
                    int endX = end[0] + NODE / 2;
                    int middleY = (startY + end[1]) / 2;
                    boolean hit = shared
                        ? nearVerticalSegment(x, y, startX, startY, middleY, tolerance)
                            || nearHorizontalSegment(x, y, startX, endX, middleY, tolerance)
                        : nearVerticalSegment(x, y, endX, middleY, end[1], tolerance);
                    if (!hit) continue;
                    recipeChoices = RecipeChoicesWindow.open(nodes.get(entry.getKey()), nodes.get(child));
                    if (recipeChoices != null) return true;
                }
            }
        }
        for (int index = 0; index < cycleLinks.size(); index++) {
            var link = cycleLinks.get(index);
            for (int rail = 0; rail < 2; rail++) {
                int[][] points = cyclePoints(link, index, rail);
                for (int point = 1; point < points.length; point++) {
                    int[] from = points[point - 1];
                    int[] to = points[point];
                    boolean hit = from[0] == to[0]
                        ? nearVerticalSegment(x, y, from[0], from[1], to[1], tolerance)
                        : nearHorizontalSegment(x, y, from[0], to[0], from[1], tolerance);
                    if (!hit) continue;
                    recipeChoices = RecipeChoicesWindow.open(nodes.get(link.source()), nodes.get(link.leaf()));
                    if (recipeChoices != null) return true;
                }
            }
        }
        return false;
    }

    private static boolean nearVerticalSegment(double x, double y, double lineX, double startY,
                                                double endY, double tolerance) {
        return Math.abs(x - lineX) <= tolerance
            && y >= Math.min(startY, endY) - tolerance
            && y <= Math.max(startY, endY) + tolerance;
    }

    private static boolean nearHorizontalSegment(double x, double y, double startX, double endX,
                                                  double lineY, double tolerance) {
        return Math.abs(y - lineY) <= tolerance
            && x >= Math.min(startX, endX) - tolerance
            && x <= Math.max(startX, endX) + tolerance;
    }

    private int nodeAt(double mouseX, double mouseY) {
        for (int index = 0; index < nodes.size(); index++) {
            int[] position = positions.get(index);
            if (position == null) {
                continue;
            }
            int left = lastOriginX + Math.round(position[0] * scale);
            int top = lastOriginY + Math.round(position[1] * scale);
            int size = Math.round(NODE * scale);
            if (mouseX >= left && mouseX < left + size && mouseY >= top && mouseY < top + size) {
                return index;
            }
        }
        return -1;
    }

    private boolean insideTree(double mouseX, double mouseY) {
        return inRect(mouseX, mouseY, xAxis.start, yAxis.start, xAxis.length, yAxis.length);
    }

    private void renderScrollBars(GuiGraphicsExtractor graphics) {
        if (yAxis.scrollable()) {
            int right = xAxis.end() + SCROLL_BAR_HIT;
            int barX = right - SCROLL_BAR_THICKNESS;
            graphics.fill(barX, yAxis.start, right, yAxis.end(), 0x40000000);
            bevel(graphics, barX, yAxis.thumbStart(scrollY), SCROLL_BAR_THICKNESS, yAxis.thumbLength(),
                SILVER, LIGHT_EDGE, DARK_EDGE);
        }
        if (xAxis.scrollable()) {
            int bottom = yAxis.end() + SCROLL_BAR_HIT;
            int barY = bottom - SCROLL_BAR_THICKNESS;
            graphics.fill(xAxis.start, barY, xAxis.end(), bottom, 0x40000000);
            bevel(graphics, xAxis.thumbStart(scrollX), barY, xAxis.thumbLength(), SCROLL_BAR_THICKNESS,
                SILVER, LIGHT_EDGE, DARK_EDGE);
        }
    }

    public void setOptions(boolean toStorage, boolean inventoryAllowed) {
        this.outputToStorage = toStorage;
        this.inventoryAllowed = inventoryAllowed;
    }

    private Rect2i inventoryOptionsBounds() {
        return footer.inventory();
    }

    public boolean outputToStorage() { return outputToStorage; }

    private void renderFooter(GuiGraphicsExtractor graphics, Font font, int mouseX, int mouseY) {
        renderLegend(graphics, font, footer.legend());
        renderInventoryOption(graphics, font, mouseX, mouseY);
        Rect2i quantityLabel = footer.quantityLabel();
        graphics.text(font, fitLabel(font, Component.translatable(rodOrder ? "anvilautotree.rod.gap" : "anvilautotree.gui.order_quantity"),
            quantityLabel.getWidth()), quantityLabel.getX(), quantityLabel.getY() + 5, INK, false);
        Component actionLabel = rodOrder ? Component.translatable("anvilautotree.rod.confirm")
            : processing ? Component.translatable(golemAvailable && golemDelegation
                ? "anvilautotree.gui.process_delegate" : "anvilautotree.gui.process_manual")
            : Component.translatable(structurePacking ? "anvilautotree.gui.structure_pack" : "anvilautotree.gui.confirm");
        renderActionButton(graphics, font, actionLabel, mouseX, mouseY);
        if (rodOrder) {
            Rect2i box = footer.quantity();
            drawCenteredLabel(graphics, font, Component.literal(Long.toString(rodGap)), box.getX(), box.getY() + 5, box.getWidth(), INK);
        } else quantityInput.extractRenderState(graphics, mouseX, mouseY, 0);
        renderButton(graphics, font, onlyMissing ? "anvilautotree.gui.filter_all" : "anvilautotree.gui.filter_only",
            footer.filter(), mouseX, mouseY, !layoutPreview, onlyMissing, 1);
        renderButton(graphics, font, "anvilautotree.gui.cancel", footer.cancel(), mouseX, mouseY, !layoutPreview, false,
            2);
        if (recipeChoices != null) return;
        if (!layoutPreview && inRect(mouseX, mouseY, inventoryOptionsBounds())) {
            graphics.setTooltipForNextFrame(font, Component.translatable(processing && !inventoryAllowed
                ? "anvilautotree.gui.process_stock" : "anvilautotree.gui.inventory_hint"), mouseX, mouseY);
        } else if (!layoutPreview && footer.processSwitch() != null && inRect(mouseX, mouseY, footer.processSwitch())) {
            graphics.setTooltipForNextFrame(font, Component.translatable("anvilautotree.gui.process_toggle_hint",
                Component.translatable(golemDelegation ? "anvilautotree.gui.process_manual"
                    : "anvilautotree.gui.process_delegate")), mouseX, mouseY);
        } else if (!layoutPreview && inRect(mouseX, mouseY, footer.quantity())) {
            if (rodOrder) {
                graphics.setTooltipForNextFrame(font, Component.translatable("anvilautotree.rod.hint"), mouseX, mouseY);
                return;
            }
            String hint = structurePacking ? "anvilautotree.gui.structure_quantity_hint" : "anvilautotree.gui.quantity_hint";
            List<Component> lines = new ArrayList<>();
            lines.add(Component.translatable(hint, storageKind.maxOrderQuantity()));
            lines.add(Component.translatable("anvilautotree.gui.quantity_scroll"));
            if (!structurePacking && (processing || pickBlock || quantity > 1) && root >= 0 && !planning && confirmEnabled) {
                long roundedQuantity = nodes.get(root).required();
                if (roundedQuantity > quantity) {
                    lines.add(Component.translatable("anvilautotree.gui.quantity_rounded", roundedQuantity));
                }
            }
            graphics.setTooltipForNextFrame(font, lines, Optional.empty(), mouseX, mouseY);
        } else if (!layoutPreview && inRect(mouseX, mouseY, footer.filter())) {
            graphics.setTooltipForNextFrame(font, List.of(
                Component.translatable("anvilautotree.gui.next_shortage"),
                Component.translatable("anvilautotree.gui.tree_keys")), Optional.empty(), mouseX, mouseY);
        } else if (!layoutPreview && inRect(mouseX, mouseY, footer.confirm())) {
            if (canSendToGrid()) {
                graphics.setTooltipForNextFrame(font, List.of(
                    Component.translatable("anvilautotree.gui.batch_hint"),
                    Component.translatable("anvilautotree.gui.batch_grid_hint")), Optional.empty(), mouseX, mouseY);
                return;
            }
            if (processing && !rodOrder) {
                graphics.setTooltipForNextFrame(font, Component.translatable("anvilautotree.gui.process_hint", actionLabel),
                    mouseX, mouseY);
                return;
            }
            graphics.setTooltipForNextFrame(font, Component.translatable(
                structurePacking
                    ? (pickBlock || storageKind.isCrate()
                        ? "anvilautotree.gui.structure_inventory_hint" : "anvilautotree.gui.structure_pack_hint")
                    : (rodOrder ? "anvilautotree.rod.hint" : pickBlock ? "anvilautotree.gui.pick_hint"
                        : smithing || quantity > 1 ? "anvilautotree.gui.batch_hint" : "anvilautotree.gui.confirm_hint")), mouseX, mouseY);
        }
    }

    private void renderActionButton(GuiGraphicsExtractor graphics, Font font, Component label, int mouseX, int mouseY) {
        Rect2i bounds = footer.confirm();
        Rect2i toggle = footer.processSwitch();
        boolean canSubmit = !layoutPreview && !busy && confirmEnabled && validQuantityInput;
        // A failed worker preview disables the label, but the inset switch must still work.
        boolean canSwitch = toggle != null && !layoutPreview && !busy;
        boolean hoverSwitch = canSwitch && inRect(mouseX, mouseY, toggle);
        renderButtonFrame(graphics, bounds, mouseX, mouseY, canSubmit || hoverSwitch, false, 0);
        int labelWidth = bounds.getWidth() - (toggle == null ? 0 : toggle.getWidth());
        drawCenteredLabel(graphics, font, label, bounds.getX(), bounds.getY() + 5, labelWidth, canSubmit ? INK : DARK_EDGE);
        if (toggle != null) renderSwitch(graphics, bounds, canSwitch, golemDelegation);
    }

    private void renderInventoryOption(GuiGraphicsExtractor graphics, Font font, int mouseX, int mouseY) {
        Rect2i bounds = footer.inventory();
        boolean enabled = inventoryAllowed && !layoutPreview && !busy;
        boolean selected = inventoryAllowed && AutoCraftClientConfig.useInventory();
        renderButtonFrame(graphics, bounds, mouseX, mouseY, enabled, false, 3);
        renderSwitch(graphics, bounds, enabled, selected);
        graphics.text(font, fitLabel(font, Component.translatable("anvilautotree.gui.inventory_source"),
            bounds.getWidth() - SWITCH_AREA_WIDTH - 5), bounds.getX() + 5, bounds.getY() + 5,
            inventoryAllowed ? INK : DARK_EDGE, false);
    }

    private static void renderSwitch(GuiGraphicsExtractor graphics, Rect2i bounds, boolean enabled, boolean selected) {
        int switchX = bounds.getX() + bounds.getWidth() - 24;
        int switchY = bounds.getY() + 4;
        bevel(graphics, switchX, switchY, 19, 10,
            selected ? BORDER_SATISFIED : 0xFF777777, DARK_EDGE, LIGHT_EDGE);
        int thumbX = switchX + (selected ? 10 : 2);
        graphics.fill(thumbX, switchY + 2, thumbX + 7, switchY + 8,
            enabled ? LIGHT_EDGE : 0xFFC6C6C6);
    }

    private void layoutQuantityInput(Rect2i bounds) {
        quantityInput.setPosition(bounds.getX(), bounds.getY());
        quantityInput.setWidth(bounds.getWidth());
    }

    private void renderButton(
        GuiGraphicsExtractor graphics, Font font, String key, Rect2i bounds,
        int mouseX, int mouseY, boolean enabled, boolean selected, int index
    ) {
        renderButtonFrame(graphics, bounds, mouseX, mouseY, enabled, selected, index);
        drawCenteredLabel(graphics, font, Component.translatable(key), bounds.getX(), bounds.getY() + 5,
            bounds.getWidth(), enabled ? INK : DARK_EDGE);
    }

    private void renderButtonFrame(
        GuiGraphicsExtractor graphics, Rect2i bounds, int mouseX, int mouseY, boolean enabled, boolean selected, int index
    ) {
        int x = bounds.getX();
        int y = bounds.getY();
        int width = bounds.getWidth();
        boolean hovered = enabled && inRect(mouseX, mouseY, bounds);
        if (crateSkin != null) {
            crateSkin.button(graphics, bounds, enabled, hovered, selected);
        } else if (windowChrome != null) {
            windowChrome.renderButton(index, graphics, enabled, hovered, selected);
        } else {
            int fill = SILVER;
            if (!enabled) {
                fill = 0xFFB7B7B7;
            } else if (hovered) {
                fill = theme.hover();
            } else if (selected) {
                fill = theme.header();
            }
            bevel(graphics, x, y, width, BUTTON_HEIGHT, fill,
                selected ? DARK_EDGE : LIGHT_EDGE, selected ? LIGHT_EDGE : DARK_EDGE);
        }
    }

    private static void drawCenteredLabel(GuiGraphicsExtractor graphics, Font font, Component label, int x, int y, int width, int color) {
        String text = fitLabel(font, label, width - 6);
        graphics.text(font, text, x + (width - font.width(text)) / 2, y, color, false);
    }

    private static String fitLabel(Font font, Component label, int width) {
        String text = label.getString();
        if (font.width(text) <= width) {
            return text;
        }
        return font.plainSubstrByWidth(text, Math.max(0, width - font.width("…"))) + "…";
    }

    private boolean showProcessSwitch() {
        return processing && golemAvailable && !rodOrder;
    }

    private Footer createFooter() {
        int x = panelX + PADDING;
        int y = panelY + panelHeight - FOOTER;
        int width = panelWidth - PADDING * 2;
        int right = x + width;
        int inventoryWidth = 84;
        Rect2i legend = new Rect2i(x, y, width - inventoryWidth - FOOTER_GAP, BUTTON_HEIGHT);
        Rect2i inventory = new Rect2i(right - inventoryWidth, y, inventoryWidth, BUTTON_HEIGHT);

        int actionsY = y + BUTTON_HEIGHT + FOOTER_GAP;
        Rect2i quantityLabel = new Rect2i(x, actionsY, 20, BUTTON_HEIGHT);
        boolean withSwitch = showProcessSwitch();
        int quantityWidth = withSwitch ? 32 : QUANTITY_WIDTH;
        Rect2i quantity = new Rect2i(x + quantityLabel.getWidth() + FOOTER_GAP, actionsY, quantityWidth, BUTTON_HEIGHT);
        int filterX = quantity.getX() + quantityWidth + FOOTER_GAP;
        int filterWidth = Math.max(44, width / 5);
        int cancelWidth = Math.max(42, width / 5);
        if (withSwitch) {
            // Keep both action labels readable even in the 216 px window. Switching never moves the controls.
            int remaining = right - filterX - 2 * FOOTER_GAP - SWITCH_AREA_WIDTH - 53;
            filterWidth = Math.min(filterWidth, (remaining + 9) / 2);
            cancelWidth = Math.min(cancelWidth, remaining - filterWidth);
        }
        Rect2i filter = new Rect2i(filterX, actionsY, filterWidth, BUTTON_HEIGHT);
        Rect2i cancel = new Rect2i(right - cancelWidth, actionsY, cancelWidth, BUTTON_HEIGHT);
        int confirmX = filterX + filterWidth + FOOTER_GAP;
        int confirmRight = cancel.getX() - FOOTER_GAP;
        Rect2i confirm = new Rect2i(confirmX, actionsY, confirmRight - confirmX, BUTTON_HEIGHT);
        Rect2i processSwitch = withSwitch
            ? new Rect2i(confirmRight - SWITCH_AREA_WIDTH, actionsY, SWITCH_AREA_WIDTH, BUTTON_HEIGHT) : null;
        return new Footer(confirm, quantity, filter, cancel, legend, inventory, quantityLabel, processSwitch);
    }

    private record Footer(Rect2i confirm, Rect2i quantity, Rect2i filter, Rect2i cancel,
                          Rect2i legend, Rect2i inventory, Rect2i quantityLabel, Rect2i processSwitch) {
    }

    /**
     * 处理界面收到的鼠标按下（已由事件拦截层调用），返回是否消费该事件。
     */
    public boolean mousePressed(double mouseX, double mouseY, int button) {
        if (button != InputConstants.MOUSE_BUTTON_LEFT) {
            return false;
        }
        if (!active()) {
            return inIgnoreWindow(mouseX, mouseY);
        }
        ensurePlaced();
        if (recipeChoices != null) {
            pressConsumed = true;
            if (recipeChoices.click(mouseX, mouseY)) recipeChoices = null;
            return true;
        }
        boolean validBeforeClick = validQuantityInput;
        if (!layoutPreview && inRect(mouseX, mouseY, footer.quantity())) {
            if (rodOrder) return true;
            pressConsumed = true;
            boolean alreadyFocused = quantityInput.isFocused();
            quantityInput.setFocused(true);
            quantityInput.mouseClicked(new MouseButtonEvent(mouseX, mouseY, new MouseButtonInfo(button, 0)), false);
            if (!alreadyFocused) {
                quantityInput.setCursorPosition(quantityInput.getValue().length());
                quantityInput.setHighlightPos(0);
            }
            return true;
        }
        if (!layoutPreview && inRect(mouseX, mouseY, inventoryOptionsBounds())) {
            pressConsumed = true;
            if (editingQuantity()) finishQuantityEdit();
            if (inventoryAllowed && !busy) AutoCraftClient.toggleInventoryIngredients();
            return true;
        }
        if (editingQuantity()) {
            finishQuantityEdit();
        }
        // Extend the resize hit area two pixels beyond the frame.
        boolean nearBorder = inRect(mouseX, mouseY, panelX - 2, panelY - 2, panelWidth + 4, panelHeight + 4);
        int mask = nearBorder ? resizeMaskAt(mouseX, mouseY) : 0;
        if (mask == 0 && !inRect(mouseX, mouseY, panelX, panelY, panelWidth, panelHeight)) {
            return false;
        }
        pressConsumed = true;

        if (mask != 0) {
            resizing = true;
            resizeMask = mask;
            resizeStartX = panelX;
            resizeStartY = panelY;
            resizeStartWidth = panelWidth;
            resizeStartHeight = panelHeight;
            dragAnchorX = mouseX;
            dragAnchorY = mouseY;
            return true;
        }

        if (!layoutPreview && inRect(mouseX, mouseY, closeX(), panelY + PADDING, CLOSE_WIDTH, CLOSE_HEIGHT)) {
            cancel();
            return true;
        }

        if (mouseY < panelY + HEADER) {
            draggingPanel = true;
            dragAnchorX = mouseX;
            dragAnchorY = mouseY;
            dragPanelX = panelX;
            dragPanelY = panelY;
            return true;
        }
        if (layoutPreview) {
            return true;
        }
        if (mouseY >= panelY + panelHeight - FOOTER) {
            if (footer.processSwitch() != null && inRect(mouseX, mouseY, footer.processSwitch())) {
                if (!busy) AutoCraftClient.toggleGolemDelegation();
            } else if (inRect(mouseX, mouseY, footer.confirm()) && validBeforeClick) {
                tryConfirm(Minecraft.getInstance().hasShiftDown() && canSendToGrid());
            } else if (inRect(mouseX, mouseY, footer.filter())) {
                if (Minecraft.getInstance().hasShiftDown()) nextShortage();
                else toggleOnlyMissing();
            } else if (inRect(mouseX, mouseY, footer.cancel())) {
                cancel();
            }
            return true;
        }
        // 只有标题栏、边距这些「窗口边缘」区域才拖动整个窗口；
        // 树的内容区留给拖动平移，否则树没法在窗口里挪动。
        // 滚动条可以直接抓：点轨道会把滑块跳过去，随后继续拖动。
        if (yAxis.scrollable() && inRect(mouseX, mouseY, xAxis.end(), yAxis.start, SCROLL_BAR_HIT, yAxis.length)) {
            scrollY = yAxis.press(mouseY, scrollY);
            draggingScrollY = true;
            scrollDragAnchor = mouseY;
            scrollDragStart = scrollY;
            return true;
        }
        if (xAxis.scrollable() && inRect(mouseX, mouseY, xAxis.start, yAxis.end(), xAxis.length, SCROLL_BAR_HIT)) {
            scrollX = xAxis.press(mouseX, scrollX);
            draggingScrollX = true;
            scrollDragAnchor = mouseX;
            scrollDragStart = scrollX;
            return true;
        }
        if (!planning && insideTree(mouseX, mouseY)
            && openRecipeChoices(mouseX, mouseY)) return true;
        boolean canPan = xAxis.scrollable() || yAxis.scrollable();
        if (!canPan || !insideTree(mouseX, mouseY)) {
            draggingPanel = true;
            dragAnchorX = mouseX;
            dragAnchorY = mouseY;
            dragPanelX = panelX;
            dragPanelY = panelY;
            return true;
        }
        draggingContent = true;
        dragAnchorX = mouseX;
        dragAnchorY = mouseY;
        dragScrollX = scrollX;
        dragScrollY = scrollY;
        return true;
    }

    /**
     * 命中四边/四角的缩放区域时返回位掩码：1 左、2 右、4 上、8 下，否则 0。
     */
    private int resizeMaskAt(double mouseX, double mouseY) {
        int mask = 0;
        if (mouseX <= panelX + RESIZE_BAND) {
            mask |= 1;
        }
        if (mouseX >= panelX + panelWidth - RESIZE_BAND) {
            mask |= 2;
        }
        if (mouseY <= panelY + RESIZE_BAND) {
            mask |= 4;
        }
        if (mouseY >= panelY + panelHeight - RESIZE_BAND) {
            mask |= 8;
        }
        return mask;
    }

    /**
     * 处理拖动，返回是否消费该事件。
     *
     * <p>按下时若面板还在、拖动途中面板被关闭（例如点了「取消」），残余的拖动仍然吞掉，
     * 避免把半截拖动传给下层的终端界面。</p>
     */
    public boolean mouseDragged(double mouseX, double mouseY, int button) {
        if (button != InputConstants.MOUSE_BUTTON_LEFT) {
            return false;
        }
        if (resizing && active()) {
            resizeTo(mouseX, mouseY);
            return true;
        }
        if (draggingPanel && active()) {
            Minecraft minecraft = Minecraft.getInstance();
            int screenWidth = minecraft.getWindow().getGuiScaledWidth();
            int screenHeight = minecraft.getWindow().getGuiScaledHeight();
            requestedX = clampInt(dragPanelX + (int) Math.round(mouseX - dragAnchorX), 0, screenWidth - panelWidth);
            requestedY = clampInt(dragPanelY + (int) Math.round(mouseY - dragAnchorY), 0, screenHeight - panelHeight);
            ensurePlaced();
            return true;
        }
        if (draggingScrollY && active()) {
            scrollY = yAxis.drag(scrollDragStart, mouseY - scrollDragAnchor);
            return true;
        }
        if (draggingScrollX && active()) {
            scrollX = xAxis.drag(scrollDragStart, mouseX - scrollDragAnchor);
            return true;
        }
        if (draggingContent && active()) {
            scrollX = xAxis.limit(dragScrollX - (mouseX - dragAnchorX) / scale);
            scrollY = yAxis.limit(dragScrollY - (mouseY - dragAnchorY) / scale);
            return true;
        }
        return pressConsumed;
    }

    private void resizeTo(double mouseX, double mouseY) {
        Minecraft minecraft = Minecraft.getInstance();
        int screenWidth = minecraft.getWindow().getGuiScaledWidth();
        int screenHeight = minecraft.getWindow().getGuiScaledHeight();
        int minWidth = Math.min(AutoCraftClientConfig.MIN_WIDTH, screenWidth);
        int minHeight = Math.min(AutoCraftClientConfig.MIN_HEIGHT, screenHeight);
        int deltaX = (int) Math.round(mouseX - dragAnchorX);
        int deltaY = (int) Math.round(mouseY - dragAnchorY);

        int newX = resizeStartX;
        int newY = resizeStartY;
        int newWidth = resizeStartWidth;
        int newHeight = resizeStartHeight;

        if ((resizeMask & 1) != 0) {
            newX = clampInt(resizeStartX + deltaX, 0, resizeStartX + resizeStartWidth - minWidth);
            newWidth = resizeStartX + resizeStartWidth - newX;
        } else if ((resizeMask & 2) != 0) {
            newWidth = clampInt(resizeStartWidth + deltaX, minWidth, screenWidth - resizeStartX);
        }
        if ((resizeMask & 4) != 0) {
            newY = clampInt(resizeStartY + deltaY, 0, resizeStartY + resizeStartHeight - minHeight);
            newHeight = resizeStartY + resizeStartHeight - newY;
        } else if ((resizeMask & 8) != 0) {
            newHeight = clampInt(resizeStartHeight + deltaY, minHeight, screenHeight - resizeStartY);
        }

        if ((resizeMask & 3) != 0) {
            requestedX = newX;
            requestedWidth = newWidth;
        }
        if ((resizeMask & 12) != 0) {
            requestedY = newY;
            requestedHeight = newHeight;
        }
        ensurePlaced();
    }

    /**
     * 处理鼠标释放，返回是否消费该事件。
     */
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button != InputConstants.MOUSE_BUTTON_LEFT) {
            return false;
        }
        boolean consuming = pressConsumed || draggingPanel || draggingContent || draggingScrollX || draggingScrollY || resizing;
        pressConsumed = false;
        draggingPanel = false;
        draggingContent = false;
        draggingScrollX = false;
        draggingScrollY = false;
        resizing = false;
        resizeMask = 0;
        return consuming || inIgnoreWindow(mouseX, mouseY);
    }

    /**
     * 处理滚轮，返回是否消费该事件。
     *
     * <p>按住 Ctrl 时缩放树（放大后超出的部分用滚动查看），否则按普通滚轮滚动。</p>
     */
    public boolean mouseScrolled(double mouseX, double mouseY, double deltaY, boolean horizontal) {
        if (recipeChoices != null && active()) {
            recipeChoices.scroll(deltaY);
            return true;
        }
        if (!active() || layoutPreview) {
            return false;
        }
        ensurePlaced();
        if (inRect(mouseX, mouseY, footer.quantity())) {
            if (!rodOrder && !horizontal && deltaY != 0 && storageKind.supportsBatch()) {
                int step = Minecraft.getInstance().hasControlDown() ? 64 : Minecraft.getInstance().hasShiftDown() ? 8 : 1;
                int next = clampInt(quantity + (deltaY > 0 ? step : -step), 1, storageKind.maxOrderQuantity());
                quantityInput.setValue(Integer.toString(next));
            }
            return true;
        }
        int viewX = panelX + PADDING;
        int viewY = panelY + HEADER;
        int viewWidth = panelWidth - PADDING * 2;
        int viewHeight = viewHeight();
        if (!inRect(mouseX, mouseY, viewX, viewY, viewWidth, viewHeight)) {
            return false;
        }
        if (Minecraft.getInstance().hasControlDown()) {
            double treeX = (mouseX - xAxis.origin(scrollX)) / scale;
            double treeY = (mouseY - yAxis.origin(scrollY)) / scale;
            float factor = deltaY > 0.0D ? ZOOM_STEP : 1.0F / ZOOM_STEP;
            zoom = (float) clamp(zoom * factor, MIN_SCALE, MAX_SCALE / MIN_AUTOFIT_SCALE);
            ensurePlaced();
            scrollX = xAxis.anchor(treeX, mouseX);
            scrollY = yAxis.anchor(treeY, mouseY);
            return true;
        }
        if (horizontal || Minecraft.getInstance().hasShiftDown() || !yAxis.scrollable()) {
            scrollX = xAxis.limit(scrollX - deltaY * 12.0D / scale);
        } else {
            scrollY = yAxis.limit(scrollY - deltaY * 12.0D / scale);
        }
        return true;
    }

    // Failed recipes also mark their parents red. Jump to the unresolved leaves only.
    private void nextShortage() {
        if (planning) return;
        for (int step = 1; step <= nodes.size(); step++) {
            int index = (focusedShortage + step) % nodes.size();
            int[] pos = positions.get(index);
            if (pos == null || !nodes.get(index).missing() || children.containsKey(index)) continue;
            focusedShortage = index;
            zoom = Math.max(zoom, 1.0F);
            ensurePlaced();
            scrollX = xAxis.center(pos[0] + NODE / 2.0);
            scrollY = yAxis.center(pos[1] + NODE / 2.0);
            return;
        }
    }

    private void toggleOnlyMissing() {
        onlyMissing = !onlyMissing;
        scrollX = 0.0D;
        scrollY = 0.0D;
        rebuild();
        ensurePlaced();
        centerRoot();
    }

    private void centerRoot() {
        int[] position = positions.get(root);
        if (position != null) {
            scrollX = xAxis.center(position[0] + NODE / 2.0);
        }
    }

    void focusRoot() {
        ensurePlaced();
        centerRoot();
        scrollY = 0.0D;
    }

    private boolean canSendToGrid() {
        return false;
    }

    private void tryConfirm(boolean toGrid) {
        if (!confirmEnabled || !validQuantityInput || busy) {
            return;
        }
        busy = true;
        Consumer<Boolean> callback = onConfirm;
        hide();
        ignoreInputBefore = System.currentTimeMillis() + IGNORE_INPUT_MS;
        callback.accept(toGrid);
    }

    private void cancel() {
        Runnable callback = onCancel;
        hide();
        ignoreInputBefore = System.currentTimeMillis() + IGNORE_INPUT_MS;
        callback.run();
    }

    /**
     * 面板刚被自己的按钮关掉时，短时间内仍然吞掉落在原面板范围内的点击。
     *
     * <p>否则双击「开始合成」的第二下会穿透到下层终端界面，把物品抓到光标上。</p>
     */
    private boolean inIgnoreWindow(double mouseX, double mouseY) {
        if (System.currentTimeMillis() >= ignoreInputBefore) {
            return false;
        }
        return inRect(mouseX, mouseY, panelX, panelY, panelWidth, panelHeight);
    }

    private void ensurePlaced() {
        Minecraft minecraft = Minecraft.getInstance();
        int screenWidth = minecraft.getWindow().getGuiScaledWidth();
        int screenHeight = minecraft.getWindow().getGuiScaledHeight();
        int previousX = panelX;
        int previousY = panelY;
        int previousWidth = panelWidth;
        int previousHeight = panelHeight;
        panelWidth = Math.min(requestedWidth, screenWidth);
        panelHeight = Math.min(requestedHeight, screenHeight);
        int defaultX = screenWidth - panelWidth - 12;
        int defaultY = (screenHeight - panelHeight) / 2;
        panelX = clampInt(requestedX == AutoCraftClientConfig.AUTO_POSITION ? defaultX : requestedX, 0, screenWidth - panelWidth);
        panelY = clampInt(requestedY == AutoCraftClientConfig.AUTO_POSITION ? defaultY : requestedY, 0, screenHeight - panelHeight);

        if (quantityInput != null && (footer == null || (footer.processSwitch() != null) != showProcessSwitch()
            || panelX != previousX || panelY != previousY
            || panelWidth != previousWidth || panelHeight != previousHeight)) {
            footer = createFooter();
            layoutQuantityInput(footer.quantity());
            if (windowChrome == null && ModList.get().isLoaded("anvillib_ui")) {
                windowChrome = new AnvilLibWindow(4);
            }
            if (windowChrome != null) {
                windowChrome.layout(panelX, panelY, panelWidth, panelHeight, footer.confirm(), footer.filter(), footer.cancel());
                windowChrome.layoutButton(3, footer.inventory());
            }
        }

        int viewWidth = panelWidth - 2 * (PADDING + VIEW_SIDE);
        int viewHeight = viewHeight();
        if (root < 0 || contentWidth <= 0 || contentHeight <= 0) {
            scale = 1.0F;
        } else {
            float fit = Math.min(1.0F, Math.min(
                (float) (viewWidth - TREE_INSET * 2) / contentWidth,
                (float) (viewHeight - TREE_INSET * 2) / contentHeight
            ));
            scale = (float) clamp(Math.max(MIN_AUTOFIT_SCALE, fit) * zoom, MIN_SCALE, MAX_SCALE);
        }
        // One bar can make the other necessary. Reserve the full hit strip outside the tree.
        int scaledWidth = Math.round(contentWidth * scale);
        int scaledHeight = Math.round(contentHeight * scale);
        boolean horizontal = scaledWidth + 2 * TREE_INSET > viewWidth;
        if (scaledHeight + 2 * TREE_INSET > viewHeight - (horizontal ? SCROLL_BAR_HIT : 0)) {
            viewWidth -= SCROLL_BAR_HIT;
        }
        if (scaledWidth + 2 * TREE_INSET > viewWidth) viewHeight -= SCROLL_BAR_HIT;
        xAxis = new ScrollAxis(panelX + PADDING + VIEW_SIDE, Math.max(1, viewWidth), scaledWidth, scale);
        yAxis = new ScrollAxis(panelY + HEADER, Math.max(1, viewHeight), scaledHeight, scale);
    }

    private int viewHeight() {
        return viewHeight(statusLines(Minecraft.getInstance().font).size());
    }

    private int viewHeight(int statusLineCount) {
        return Math.max(1, panelHeight - HEADER - FOOTER - PADDING - statusLineCount * 10);
    }

    private void rebuild() {
        processingRecipes.clear();
        focusedShortage = -1;
        root = -1;
        Map<Integer, List<Integer>> allChildren = new HashMap<>();
        for (int index = 0; index < nodes.size(); index++) {
            int parent = nodes.get(index).parent();
            if (parent < 0) {
                if (root < 0) {
                    root = index;
                }
                continue;
            }
            allChildren.computeIfAbsent(parent, key -> new ArrayList<>()).add(index);
        }

        Map<Integer, Integer> cycleTargets = new HashMap<>();
        for (int index = 0; index < nodes.size(); index++) {
            var node = nodes.get(index);
            if (!node.missing() || node.crafts() > 0 || node.recipeId().isPresent()
                || allChildren.containsKey(index)) continue;
            int ancestor = node.parent();
            for (int depth = 0; ancestor >= 0 && ancestor < nodes.size() && depth < nodes.size(); depth++) {
                var parent = nodes.get(ancestor);
                if (parent.recipeId().isPresent()
                    && ItemStack.isSameItemSameComponents(node.stack(), parent.stack())) {
                    cycleTargets.put(index, ancestor);
                    break;
                }
                ancestor = parent.parent();
            }
        }

        boolean[] keep = new boolean[nodes.size()];
        boolean anyMissing = false;
        if (onlyMissing) {
            for (int index = 0; index < nodes.size(); index++) {
                if (needsAttention(nodes.get(index))) {
                    anyMissing = true;
                    break;
                }
            }
            if (!anyMissing) {
                for (int index = 0; index < nodes.size(); index++) {
                    keep[index] = true;
                }
            } else if (root >= 0) {
                markMissingBranch(root, allChildren, keep);
            }
        } else {
            for (int index = 0; index < nodes.size(); index++) {
                keep[index] = true;
            }
        }

        Map<Integer, List<Integer>> childMap = new HashMap<>();
        for (int index = 0; index < nodes.size(); index++) {
            if (!keep[index] || cycleTargets.containsKey(index)) {
                continue;
            }
            int parent = nodes.get(index).parent();
            if (parent < 0) {
                if (root < 0) {
                    root = index;
                }
                continue;
            }
            if (keep[parent]) {
                childMap.computeIfAbsent(parent, key -> new ArrayList<>()).add(index);
            }
        }
        children = childMap;
        var reversible = new java.util.HashSet<Integer>();
        var conversions = children.isEmpty() ? java.util.Set.<ReversibleRecipes.Edge>of()
            : ReversibleRecipes.at(Minecraft.getInstance().level);
        for (var entry : children.entrySet()) {
            var parent = nodes.get(entry.getKey());
            if (parent.recipeId().isEmpty()) continue;
            var output = dev.lanhuo.anvilautotree.craft.StackKey.of(parent.stack());
            for (int child : entry.getValue()) {
                var input = dev.lanhuo.anvilautotree.craft.StackKey.of(nodes.get(child).stack());
                if (conversions.contains(new ReversibleRecipes.Edge(parent.recipeId().get(), output, input))) {
                    reversible.add(child);
                }
            }
        }
        reversibleEdges = java.util.Set.copyOf(reversible);
        var loops = new ArrayList<CycleLink>();
        for (int index = 0; index < nodes.size(); index++) {
            Integer ancestor = cycleTargets.get(index);
            int parent = nodes.get(index).parent();
            if (ancestor != null && parent >= 0 && keep[index] && keep[parent] && keep[ancestor]) {
                loops.add(new CycleLink(parent, ancestor, index));
            }
        }
        cycleLinks = List.copyOf(loops);
        positions = new HashMap<>();
        widths = new HashMap<>();
        if (root < 0 || nodes.isEmpty()) {
            contentWidth = 0;
            contentHeight = 0;
            return;
        }
        int treeWidth = subtreeWidth(root);
        cycleRouteX = treeWidth + 8;
        contentWidth = treeWidth + (cycleLinks.isEmpty() ? 0 : 14 + cycleLinks.size() * 10);
        int depth = place(root, 0, 0);
        contentHeight = depth * (NODE + GAP_Y) + NODE;
        if (!cycleLinks.isEmpty()) {
            for (var position : positions.values()) position[1] += GAP_Y;
            contentHeight += GAP_Y * 2;
        }
    }

    /**
     * 需要关注的节点：库存不足、要靠合成补齐（橙色），或者补不齐（红色）。
     */
    private static boolean needsAttention(CraftNodePayload node) {
        return node.missing() || node.crafts() > 0;
    }

    /**
     * 标记通往缺失物品的分支：节点自身需要关注、或它的子树里有需要关注的节点，就保留。
     */
    private boolean markMissingBranch(int index, Map<Integer, List<Integer>> allChildren, boolean[] keep) {
        boolean missing = needsAttention(nodes.get(index));
        List<Integer> kids = allChildren.get(index);
        if (kids != null) {
            boolean showInputs = processingNode(nodes.get(index));
            for (int child : kids) {
                missing |= markMissingBranch(child, allChildren, keep);
                if (showInputs) keep[child] = true;
            }
        }
        if (missing) {
            keep[index] = true;
        }
        return missing;
    }

    private int subtreeWidth(int index) {
        Integer cached = widths.get(index);
        if (cached != null) {
            return cached;
        }
        List<Integer> kids = children.get(index);
        int width;
        if (kids == null || kids.isEmpty()) {
            width = NODE;
        } else {
            int sum = 0;
            for (int child : kids) {
                sum += subtreeWidth(child);
            }
            sum += GAP_X * (kids.size() - 1);
            width = Math.max(NODE, sum);
        }
        widths.put(index, width);
        return width;
    }

    private int place(int index, int left, int depth) {
        List<Integer> kids = children.get(index);
        int width = subtreeWidth(index);
        positions.put(index, new int[]{left + (width - NODE) / 2, depth * (NODE + GAP_Y)});
        int deepest = depth;
        if (kids != null && !kids.isEmpty()) {
            int cursor = left;
            for (int child : kids) {
                deepest = Math.max(deepest, place(child, cursor, depth + 1));
                cursor += subtreeWidth(child) + GAP_X;
            }
        }
        return deepest;
    }

    // All dimensions are GUI pixels except scroll, which stays in unscaled tree coordinates.
    private record ScrollAxis(int start, int length, int scaledContent, float scale) {
        int end() { return start + length; }
        int inner() { return Math.max(1, length - 2 * TREE_INSET); }
        boolean scrollable() { return scaledContent > inner(); }
        double maximum() { return Math.max(0, scaledContent - inner()) / (double) scale; }
        double limit(double scroll) { return clamp(scroll, 0.0D, maximum()); }

        int origin(double scroll) {
            return scrollable() ? start + TREE_INSET - (int) Math.round(scroll * scale)
                : start + (length - scaledContent) / 2;
        }

        double anchor(double tree, double mouse) {
            return limit(tree - (mouse - start - TREE_INSET) / scale);
        }

        double center(double tree) { return anchor(tree, start + length / 2.0); }

        int thumbLength() {
            int proportional = (int) ((long) length * inner() / Math.max(1, scaledContent));
            return Math.max(1, Math.min(length - 1, Math.max(12, proportional)));
        }

        int travel() { return Math.max(1, length - thumbLength()); }

        int thumbStart(double scroll) {
            return start + (int) Math.round(travel() * scroll / maximum());
        }

        double press(double mouse, double scroll) {
            int thumb = thumbStart(scroll);
            if (mouse >= thumb && mouse < thumb + thumbLength()) return scroll;
            return drag(0, mouse - start - thumbLength() / 2.0);
        }

        double drag(double scroll, double delta) {
            return limit(scroll + delta * maximum() / travel());
        }
    }

    private static boolean inRect(double mouseX, double mouseY, Rect2i bounds) {
        return inRect(mouseX, mouseY, bounds.getX(), bounds.getY(), bounds.getWidth(), bounds.getHeight());
    }

    private static boolean inRect(double mouseX, double mouseY, int x, int y, int width, int height) {
        return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
    }

    private static int clampInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}

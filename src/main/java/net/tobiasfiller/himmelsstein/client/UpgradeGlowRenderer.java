package net.tobiasfiller.himmelsstein.client;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.joml.Matrix4f;
import org.joml.Matrix4fStack;
import org.joml.Vector3f;

import com.google.gson.JsonSyntaxException;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexMultiConsumer;
import com.mojang.blaze3d.vertex.VertexSorting;

import net.minecraft.Util;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.PostChain;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FastColor;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.client.model.data.ModelData;
import net.tobiasfiller.himmelsstein.Himmelsstein;
import net.tobiasfiller.himmelsstein.core.utility.UpgradeGlow;
import net.tobiasfiller.himmelsstein.core.utility.UpgradeHelper;

/**
 * Visual effects of held upgraded items: coloured glint, soft halo, wide outward light and lightning.
 *
 * <p>Glint and lightning are drawn onto the screen. Halo and wide light are flat colour silhouettes
 * in two offscreen targets that a post chain blurs and adds onto the screen at the end of the frame.
 * World items (third person, other players, mobs) are collected during the level pass and flushed
 * after it, depth-tested against the world; first-person items are flushed right after the hands.
 * Shader packs draw the hand inside the level pass, so there its geometry is kept back until after
 * the level as well and flushed with the matrices of that hand pass.</p>
 *
 * <p>Baked item models are re-emitted from their quads. Items with a custom renderer (trident,
 * modded weapons) are captured while they draw: their vertices are mirrored into the effect buffers.</p>
 */
public final class UpgradeGlowRenderer {
    private static final ResourceLocation POST_CHAIN_ID =
            ResourceLocation.fromNamespaceAndPath(Himmelsstein.MODID, "shaders/post/upgrade_glow.json");
    private static final String GLOW_TARGET = "glow";
    private static final String WIDE_TARGET = "wide";
    private static final String MIST_TARGET = "mist";
    private static final String ITEM_MIST_TARGET = "item_mist";
    private static final String WORLD_DEPTH_TARGET = "world_depth";
    private static final String FINAL_RESULT = "final";

    // Halo width in pixels at 1080p for +1 and +30, scaled with the window height. The wide
    // light uses a multiple of this (RadiusMultiplier in the post chain).
    private static final float MIN_RADIUS = 4.0F;
    private static final float MAX_RADIUS = 16.0F;
    private static final float REFERENCE_HEIGHT = 1080.0F;

    // Breathing: +-15 % brightness, 2 s per cycle. Vertex colours cannot exceed 1, so silhouettes
    // are stored scaled down by the pulse peak and the post chain gain restores it.
    private static final float PULSE_AMPLITUDE = 0.15F;
    private static final float PULSE_PERIOD_MS = 2000.0F;

    private static final float GLINT_STRENGTH = 0.75F;

    private enum Phase {
        NONE,
        WORLD,
        HAND
    }

    /** Per-item effect values for the current frame. */
    private record Effect(int level, int color, float glowBrightness, float glintBrightness, boolean wide,
            boolean lightning, long millis) {
        static Effect of(int level) {
            long millis = Util.getMillis();
            float intensity = UpgradeGlow.intensity(level);
            float pulse = 1.0F + PULSE_AMPLITUDE * (float) Math.sin(millis / PULSE_PERIOD_MS * 2.0D * Math.PI);
            return new Effect(level, UpgradeGlow.color(level), intensity * pulse / (1.0F + PULSE_AMPLITUDE),
                    intensity * GLINT_STRENGTH, UpgradeGlow.hasWideAura(level), UpgradeGlow.hasHandleLightning(level),
                    millis);
        }

        float red() {
            return (color >> 16 & 0xFF) / 255.0F;
        }

        float green() {
            return (color >> 8 & 0xFF) / 255.0F;
        }

        float blue() {
            return (color & 0xFF) / 255.0F;
        }
    }

    private static final RandomSource RANDOM = RandomSource.create();
    private static final UpgradeEffectBuffers BUFFERS = new UpgradeEffectBuffers();

    private static PostChain postChain;
    private static boolean postChainFailed;
    private static int chainWidth = -1;
    private static int chainHeight = -1;

    private static Phase phase = Phase.NONE;
    private static Phase phaseBeforeWorldItem = Phase.NONE;
    private static boolean worldItemPass;
    private static boolean worldItemPassBefore;
    private static boolean worldRecorded;
    // Iris draws the first-person hand from inside the level pass, before the level is composited.
    // Everything recorded there has to be kept back and flushed with the matrices of that pass.
    private static boolean deferredHandCaptured;
    private static boolean deferredHandRecorded;
    private static final Matrix4f DEFERRED_HAND_MODELVIEW = new Matrix4f();
    private static final Matrix4f DEFERRED_HAND_PROJECTION = new Matrix4f();
    private static boolean frameDirty;
    private static boolean targetsNeedClear;
    private static int maxLevelThisFrame;
    private static CustomCapture activeCapture;

    private UpgradeGlowRenderer() {}

    /** Post chain resources are reloaded lazily after a resource reload. */
    public static void onResourcesReloaded() {
        if (postChain != null) {
            postChain.close();
            postChain = null;
        }
        postChainFailed = false;
        chainWidth = -1;
        chainHeight = -1;
    }

    static RenderTarget glowTarget() {
        return postChain == null ? null : postChain.getTempTarget(GLOW_TARGET);
    }

    static RenderTarget wideTarget() {
        return postChain == null ? null : postChain.getTempTarget(WIDE_TARGET);
    }

    static RenderTarget mistTarget() {
        return postChain == null ? null : postChain.getTempTarget(MIST_TARGET);
    }

    static RenderTarget itemMistTarget() {
        return postChain == null ? null : postChain.getTempTarget(ITEM_MIST_TARGET);
    }

    static RenderTarget worldDepthTarget() {
        return postChain == null ? null : postChain.getTempTarget(WORLD_DEPTH_TARGET);
    }

    // ---------------------------------------------------------------- frame lifecycle

    public static void beginFrame() {
        phase = Phase.NONE;
        phaseBeforeWorldItem = Phase.NONE;
        worldItemPass = false;
        worldItemPassBefore = false;
        worldRecorded = false;
        deferredHandCaptured = false;
        deferredHandRecorded = false;
        frameDirty = false;
        maxLevelThisFrame = 0;
        activeCapture = null;
        if (!UpgradeRenderTypes.shadersReady() || !ensurePostChain()) {
            return;
        }
        if (targetsNeedClear) {
            glowTarget().clear(Minecraft.ON_OSX);
            wideTarget().clear(Minecraft.ON_OSX);
            mistTarget().clear(Minecraft.ON_OSX);
            itemMistTarget().clear(Minecraft.ON_OSX);
            Minecraft.getInstance().getMainRenderTarget().bindWrite(false);
            targetsNeedClear = false;
        }
        phase = Phase.WORLD;
    }

    /** Called after the level rendered; restores the world matrices the vertices were recorded with. */
    public static void flushWorld(Matrix4f modelViewMatrix, Matrix4f projectionMatrix) {
        if (phase != Phase.WORLD) {
            return;
        }
        phase = Phase.NONE;

        RenderTarget main = Minecraft.getInstance().getMainRenderTarget();
        // Preserve the level depth: the hand pass replaces the glow targets' depth with the item
        // depth, but the final composite still needs to know what was behind the hand.
        worldDepthTarget().copyDepthFrom(main);
        main.bindWrite(false);

        if (worldRecorded) {
            glowTarget().copyDepthFrom(main);
            wideTarget().copyDepthFrom(main);
            mistTarget().copyDepthFrom(main);
            itemMistTarget().copyDepthFrom(main);
            main.bindWrite(false);

            applyMatrices(modelViewMatrix, projectionMatrix);
            BUFFERS.flush(false);
            restoreMatrices();
        }

        // The hand of a shader pack was drawn inside the level pass; its geometry is in the hand's
        // own space, so it needs that pass's matrices instead of the world ones.
        if (deferredHandRecorded) {
            Minecraft.getInstance().getMainRenderTarget().bindWrite(false);
            applyMatrices(DEFERRED_HAND_MODELVIEW, DEFERRED_HAND_PROJECTION);
            BUFFERS.flush(true);
            restoreMatrices();
        }
    }

    private static void applyMatrices(Matrix4f modelViewMatrix, Matrix4f projectionMatrix) {
        RenderSystem.backupProjectionMatrix();
        RenderSystem.setProjectionMatrix(projectionMatrix, VertexSorting.DISTANCE_TO_ORIGIN);
        Matrix4fStack modelView = RenderSystem.getModelViewStack();
        modelView.pushMatrix();
        modelView.mul(modelViewMatrix);
        RenderSystem.applyModelViewMatrix();
    }

    private static void restoreMatrices() {
        RenderSystem.getModelViewStack().popMatrix();
        RenderSystem.applyModelViewMatrix();
        RenderSystem.restoreProjectionMatrix();
    }

    /** Marks world-space item passes (e.g. the upgrade table) that should record upgrade effects. */
    public static void beginWorldItem() {
        phaseBeforeWorldItem = phase;
        worldItemPassBefore = worldItemPass;
        worldItemPass = true;
        if (phase == Phase.NONE && postChain != null && UpgradeRenderTypes.shadersReady()) {
            phase = Phase.WORLD;
        }
    }

    /** Ends a world-space item pass; the frame flush happens later at {@code AFTER_LEVEL}. */
    public static void endWorldItem() {
        phase = phaseBeforeWorldItem;
        worldItemPass = worldItemPassBefore;
    }

    public static void beginHand() {
        if (postChain != null && UpgradeRenderTypes.shadersReady()) {
            phase = Phase.HAND;
        }
    }

    /** Called right after the hands rendered, while the hand projection is still active. */
    public static void flushHand() {
        if (phase != Phase.HAND) {
            return;
        }
        phase = Phase.NONE;
        if (postChain != null) {
            // The main depth now contains the first-person item. Copy it into the offscreen targets
            // so the bolt glow is clipped by the item just like the direct bolt ribbons. The item
            // cloud is drawn without a depth test, so its own target is left alone.
            RenderTarget main = Minecraft.getInstance().getMainRenderTarget();
            glowTarget().copyDepthFrom(main);
            wideTarget().copyDepthFrom(main);
            mistTarget().copyDepthFrom(main);
            main.bindWrite(false);
        }
        BUFFERS.flush(true);
    }

    public static void composite(float partialTick) {
        phase = Phase.NONE;
        if (!frameDirty || postChain == null) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        int width = minecraft.getWindow().getWidth();
        int height = minecraft.getWindow().getHeight();

        float scale = Math.max(0.5F, height / REFERENCE_HEIGHT);
        float radius = (MIN_RADIUS + (MAX_RADIUS - MIN_RADIUS) * UpgradeGlow.progress(maxLevelThisFrame)) * scale;
        postChain.setUniform("Radius", Math.max(1.0F, radius));
        postChain.process(partialTick);

        RenderTarget main = minecraft.getMainRenderTarget();
        main.bindWrite(false);
        RenderSystem.enableBlend();
        RenderSystem.blendFunc(GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE);
        // The final pass adds halo, wide light and mist and removes everything the hand occludes.
        postChain.getTempTarget(FINAL_RESULT).blitToScreen(width, height, false);
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableBlend();
        // blitToScreen leaves the depth test disabled.
        RenderSystem.enableDepthTest();
        main.bindWrite(true);

        targetsNeedClear = true;
    }

    // ---------------------------------------------------------------- baked item models

    /**
     * Cheap gate used by the item renderer hook before it builds the transformed pose: only
     * upgraded, non-custom-rendered items in a context that has effects can produce geometry.
     */
    public static boolean hasEffects(ItemStack stack, ItemDisplayContext context, BakedModel model) {
        if (model.isCustomRenderer() || !UpgradeHelper.isUpgradable(stack) || UpgradeHelper.getLevel(stack) <= 0) {
            return false;
        }
        return context == ItemDisplayContext.GUI
                || context == ItemDisplayContext.FIRST_PERSON_LEFT_HAND
                || context == ItemDisplayContext.FIRST_PERSON_RIGHT_HAND
                || context == ItemDisplayContext.THIRD_PERSON_LEFT_HAND
                || context == ItemDisplayContext.THIRD_PERSON_RIGHT_HAND
                || (worldItemPass && context == ItemDisplayContext.FIXED);
    }

    public static void render(ItemStack stack, ItemDisplayContext context, PoseStack poseStack, BakedModel model,
            MultiBufferSource bufferSource) {
        if (context == ItemDisplayContext.GUI) {
            renderGui(stack, poseStack, model, bufferSource);
            return;
        }
        // Iris/Oculus render held items a second time for the shadow map, with the shadow camera in
        // the pose. Recording that geometry would flush it later with the main camera matrices.
        if (IrisCompat.isShadowPass()) {
            return;
        }
        PhaseContext phaseContext = phaseContextFor(context);
        if (phaseContext == null || model.isCustomRenderer()) {
            return;
        }
        UpgradeRenderTypes.PhaseTypes types = phaseContext.types();
        boolean flushHand = phaseContext.flushHand();
        UpgradeHelper.Category category = UpgradeHelper.getCategory(stack);
        int level = UpgradeHelper.getLevel(stack);
        if (category == UpgradeHelper.Category.NONE || level <= 0) {
            return;
        }
        Effect effect = Effect.of(level);
        boolean melee = category == UpgradeHelper.Category.WEAPON;
        boolean deferredHandSpace = flushHand && phase == Phase.WORLD;
        PoseStack.Pose pose = poseStack.last();
        Billboard billboard = billboard(deferredHandSpace);

        VertexConsumer glow = BUFFERS.get(types.glow(), flushHand, UpgradeEffectBuffers.SILHOUETTE);
        VertexConsumer wideGlow = effect.wide()
                ? BUFFERS.get(types.wide(), flushHand, UpgradeEffectBuffers.SILHOUETTE) : null;
        VertexConsumer glint = BUFFERS.get(types.glint(), flushHand, UpgradeEffectBuffers.GLINT);
        List<Vector3f> outline = effect.lightning() && !melee ? new ArrayList<>() : null;

        // The item mist is placed from the emitted geometry, not from a model-space anchor: the
        // pose already has the vanilla -0.5 centring applied, so item models are centred on the
        // origin and (0.5, 0.5, 0.5) would be a corner.
        List<Vector3f> itemPoints = UpgradeGlow.hasItemMist(level) ? new ArrayList<>() : null;
        for (BakedModel pass : model.getRenderPasses(stack, true)) {
            for (Direction direction : Direction.values()) {
                for (BakedQuad quad : quads(pass, direction)) {
                    emit(quad, pose, glow, wideGlow, glint, effect, outline);
                    if (itemPoints != null) {
                        collect(pose, quad, itemPoints);
                    }
                }
            }
            for (BakedQuad quad : quads(pass, null)) {
                emit(quad, pose, glow, wideGlow, glint, effect, outline);
                if (itemPoints != null) {
                    collect(pose, quad, itemPoints);
                }
            }
        }

        if (itemPoints != null && !itemPoints.isEmpty()) {
            renderItemMist(types, pose, itemPoints, billboard, effect, flushHand, deferredHandSpace);
        }
        if (UpgradeGlow.hasHandAura(level)) {
            renderHandAura(types, pose, effect, flushHand, category == UpgradeHelper.Category.PROJECTILE,
                    deferredHandSpace);
        }

        if (effect.lightning()) {
            renderLightning(types, flushHand, pose, effect, melee ? UpgradeLightning.Frame.MELEE
                    : UpgradeLightning.Frame.PROJECTILE, outline == null ? List.of() : outline, stack);
        }
        markRecorded(level, flushHand);
    }

    /**
     * Glint on an item icon in a GUI. It is written into the GUI's own buffer source, so it is
     * flushed together with the item and stays below later GUI layers (tooltips, dragged stack).
     */
    private static void renderGui(ItemStack stack, PoseStack poseStack, BakedModel model,
            MultiBufferSource bufferSource) {
        if (model.isCustomRenderer()) {
            return;
        }
        int level = UpgradeHelper.getLevel(stack);
        if (UpgradeHelper.getCategory(stack) == UpgradeHelper.Category.NONE || level <= 0) {
            return;
        }
        Effect effect = Effect.of(level);
        float scale = effect.glintBrightness();
        float red = effect.red() * scale;
        float green = effect.green() * scale;
        float blue = effect.blue() * scale;

        VertexConsumer glint = bufferSource.getBuffer(UpgradeRenderTypes.GUI_GLINT);
        PoseStack.Pose pose = poseStack.last();
        for (BakedModel pass : model.getRenderPasses(stack, true)) {
            for (Direction direction : Direction.values()) {
                for (BakedQuad quad : quads(pass, direction)) {
                    put(glint, pose, quad, red, green, blue);
                }
            }
            for (BakedQuad quad : quads(pass, null)) {
                put(glint, pose, quad, red, green, blue);
            }
        }
    }

    private static List<BakedQuad> quads(BakedModel model, Direction direction) {
        RANDOM.setSeed(42L);
        return model.getQuads(null, direction, RANDOM, ModelData.EMPTY, null);
    }

    private static void emit(BakedQuad quad, PoseStack.Pose pose, VertexConsumer glow, VertexConsumer wideGlow,
            VertexConsumer glint, Effect effect, List<Vector3f> outline) {
        float glowScale = effect.glowBrightness();
        float glintScale = effect.glintBrightness();
        put(glow, pose, quad, effect.red() * glowScale, effect.green() * glowScale, effect.blue() * glowScale);
        if (wideGlow != null) {
            put(wideGlow, pose, quad, effect.red() * glowScale, effect.green() * glowScale, effect.blue() * glowScale);
        }
        put(glint, pose, quad, effect.red() * glintScale, effect.green() * glintScale, effect.blue() * glintScale);

        // Side faces of generated item models trace the sprite outline.
        if (outline != null && quad.getDirection().getAxis() != Direction.Axis.Z) {
            outline.add(center(quad));
        }
    }

    private static void put(VertexConsumer consumer, PoseStack.Pose pose, BakedQuad quad, float red, float green,
            float blue) {
        consumer.putBulkData(pose, quad, red, green, blue, 1.0F, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY);
    }

    private static Vector3f center(BakedQuad quad) {
        int[] vertices = quad.getVertices();
        int stride = vertices.length / 4;
        Vector3f center = new Vector3f();
        for (int i = 0; i < 4; i++) {
            center.add(Float.intBitsToFloat(vertices[i * stride]), Float.intBitsToFloat(vertices[i * stride + 1]),
                    Float.intBitsToFloat(vertices[i * stride + 2]));
        }
        return center.mul(0.25F);
    }

    /** Adds the transformed corners of a quad to the point cloud used to place the item mist. */
    private static void collect(PoseStack.Pose pose, BakedQuad quad, List<Vector3f> points) {
        int[] vertices = quad.getVertices();
        if (vertices.length < 12) {
            return;
        }
        int stride = vertices.length / 4;
        for (int i = 0; i < 4; i++) {
            points.add(pose.pose().transformPosition(new Vector3f(
                    Float.intBitsToFloat(vertices[i * stride]),
                    Float.intBitsToFloat(vertices[i * stride + 1]),
                    Float.intBitsToFloat(vertices[i * stride + 2]))));
        }
    }

    // ---------------------------------------------------------------- misty auras

    // Swords hold at the lower part of the model; bows/crossbows are gripped in the middle.
    private static final Vector3f GRIP_ANCHOR = new Vector3f(0.25F, 0.25F, 0.5F);
    private static final Vector3f MIDDLE_ANCHOR = new Vector3f(0.5F, 0.5F, 0.5F);
    /** Fixed size of the +5 item cloud: radius ~0.7 model units, so it reaches past the item silhouette. */
    private static final float ITEM_MIST_SIZE = 1.4F;
    /** Slightly reduced brightness to balance the larger cloud. */
    private static final float ITEM_MIST_BRIGHTNESS = 2.0F;
    /** Small gap so the cloud does not z-fight with the item point it is placed in front of. */
    private static final float ITEM_MIST_GAP = 1.0E-3F;

    /** Cloud hugging the item itself; active from +5 and independent of the hand aura. */
    private static void renderItemMist(UpgradeRenderTypes.PhaseTypes types, PoseStack.Pose pose,
            List<Vector3f> points, Billboard billboard, Effect effect, boolean hand, boolean deferredHandSpace) {
        Vector3f center = capturedCenter(points);
        // Size is the length of one model unit in this pose, independent of the anchor.
        Vector3f unit = pose.pose().transformPosition(new Vector3f(1.0F, 0.0F, 0.0F))
                .sub(pose.pose().transformPosition(new Vector3f(0.0F, 0.0F, 0.0F)));
        float half = Math.max(0.05F, unit.length() * ITEM_MIST_SIZE * 0.5F);
        renderMistCloud(itemMistType(types, hand), center, half, mistColor(effect, ITEM_MIST_BRIGHTNESS), hand,
                deferredHandSpace, effect.millis(), itemMistDepthOffset(points, center, billboard, hand));
    }

    /**
     * Soft, cloudy aura around the hand holding the item. Three overlapping quads are billboarded
     * towards the camera and drawn into the mist target, which the post chain blurs and adds on top.
     */
    private static void renderHandAura(UpgradeRenderTypes.PhaseTypes types, PoseStack.Pose pose, Effect effect,
            boolean hand, boolean middleAnchor, boolean deferredHandSpace) {
        float progress = UpgradeGlow.handAuraProgress(effect.level());
        float size = (1.2F + 1.0F * progress) / 3.0F;
        Vector3f anchor = middleAnchor ? MIDDLE_ANCHOR : GRIP_ANCHOR;
        Vector3f center = pose.pose().transformPosition(new Vector3f(anchor));
        Vector3f unit = pose.pose().transformPosition(new Vector3f(anchor.x + 1.0F, anchor.y, anchor.z)).sub(center);
        float half = Math.max(0.05F, unit.length() * size * 0.5F);
        renderHandAura(types, center, half, effect, hand, deferredHandSpace);
    }

    private static void renderHandAura(UpgradeRenderTypes.PhaseTypes types, Vector3f center, float half,
            Effect effect, boolean hand, boolean deferredHandSpace) {
        float progress = UpgradeGlow.handAuraProgress(effect.level());
        renderMistCloud(types.mist(), center, half, mistColor(effect, (0.55F + 0.45F * progress) * 4.0F), hand,
                deferredHandSpace, effect.millis(), 0.0F);
    }

    private static int mistColor(Effect effect, float multiplier) {
        float brightness = effect.glowBrightness() * multiplier;
        return FastColor.ARGB32.color(255, Math.round(effect.red() * brightness * 255.0F),
                Math.round(effect.green() * brightness * 255.0F),
                Math.round(effect.blue() * brightness * 255.0F));
    }

    /** The first-person cloud is not depth tested, the world cloud is. */
    private static RenderType itemMistType(UpgradeRenderTypes.PhaseTypes types, boolean hand) {
        return hand ? UpgradeRenderTypes.FIRST_PERSON_ITEM_MIST : types.itemMist();
    }

    /**
     * The world cloud is billboarded with the camera axes, so it is a plane of constant depth. It is
     * flushed after the items and tested against their depth, which would slice the cloud wherever
     * the item's own surface lies in front of that plane. Moving the cloud towards the camera by the
     * item's foremost point keeps the whole cloud intact while terrain in front still occludes it.
     *
     * <p>The first-person cloud is drawn without a depth test, so it needs no shift.</p>
     */
    private static float itemMistDepthOffset(List<Vector3f> points, Vector3f center, Billboard billboard,
            boolean hand) {
        if (hand) {
            return 0.0F;
        }
        float front = 0.0F;
        for (Vector3f point : points) {
            front = Math.max(front, frontOf(point, center, billboard.toCamera()));
        }
        return Math.max(0.0F, front) + ITEM_MIST_GAP;
    }

    /** Draws the three slowly rotating, camera-facing quads shared by both mist effects. */
    private static void renderMistCloud(RenderType mistType, Vector3f center, float half, int color,
            boolean hand, boolean deferredHandSpace, long millis, float depthOffset) {
        // Both phases write into a pose space that the shader rotates by the camera view. The
        // first-person pose of the vanilla renderer is pre-multiplied by the inverse camera
        // rotation, so the world-space camera axes are the correct billboard axes there.
        Billboard billboard = billboard(deferredHandSpace);
        Vector3f right = billboard.right();
        Vector3f up = billboard.up();
        Vector3f cloudCenter = new Vector3f(center).fma(depthOffset, billboard.toCamera());

        VertexConsumer mist = BUFFERS.get(mistType, hand, UpgradeEffectBuffers.SILHOUETTE);
        for (int i = 0; i < 3; i++) {
            float angle = (float) (millis * 0.00018D + i * Math.PI / 3.0D);
            float scale = (0.72F + 0.18F * i) * half;
            float cos = (float) Math.cos(angle);
            float sin = (float) Math.sin(angle);

            Vector3f r = new Vector3f(right).mul(cos);
            r.add(new Vector3f(up).mul(sin));
            r.mul(scale);
            Vector3f u = new Vector3f(up).mul(cos);
            u.sub(new Vector3f(right).mul(sin));
            u.mul(scale);

            emitMistQuad(mist, cloudCenter, r, u, color);
        }
    }

    /** Camera-facing axes in the space the effects are emitted in, plus the direction towards the camera. */
    private record Billboard(Vector3f right, Vector3f up, Vector3f toCamera) {}

    private static Billboard billboard(boolean deferredHandSpace) {
        Vector3f right = new Vector3f();
        Vector3f up = new Vector3f();
        if (deferredHandSpace) {
            // A shader pack renders the hand without the inverse camera rotation, so its space is
            // screen aligned already: the billboard axes are the ones that the recorded pose maps
            // onto the screen axes.
            Matrix4f inverse = new Matrix4f(DEFERRED_HAND_MODELVIEW).invert();
            right.set(1.0F, 0.0F, 0.0F);
            up.set(0.0F, 1.0F, 0.0F);
            inverse.transformDirection(right);
            inverse.transformDirection(up);
        } else {
            Camera camera = Minecraft.getInstance().gameRenderer.getMainCamera();
            right.set(camera.getLeftVector()).negate();
            up.set(camera.getUpVector());
        }
        // right x up points out of the screen, towards the camera.
        Vector3f toCamera = new Vector3f(right).cross(up).normalize();
        return new Billboard(right, up, toCamera);
    }

    /** How far a point lies in front of {@code center}, along the billboard normal. */
    private static float frontOf(Vector3f point, Vector3f center, Vector3f toCamera) {
        return (point.x - center.x) * toCamera.x + (point.y - center.y) * toCamera.y
                + (point.z - center.z) * toCamera.z;
    }

    private static void emitMistQuad(VertexConsumer consumer, Vector3f center, Vector3f r, Vector3f u, int color) {
        float x0 = center.x - r.x - u.x;
        float y0 = center.y - r.y - u.y;
        float z0 = center.z - r.z - u.z;
        float x1 = center.x + r.x - u.x;
        float y1 = center.y + r.y - u.y;
        float z1 = center.z + r.z - u.z;
        float x2 = center.x + r.x + u.x;
        float y2 = center.y + r.y + u.y;
        float z2 = center.z + r.z + u.z;
        float x3 = center.x - r.x + u.x;
        float y3 = center.y - r.y + u.y;
        float z3 = center.z - r.z + u.z;

        consumer.addVertex(x0, y0, z0, color, 0.0F, 1.0F, OverlayTexture.NO_OVERLAY, LightTexture.FULL_BRIGHT,
                0.0F, 0.0F, 1.0F);
        consumer.addVertex(x1, y1, z1, color, 1.0F, 1.0F, OverlayTexture.NO_OVERLAY, LightTexture.FULL_BRIGHT,
                0.0F, 0.0F, 1.0F);
        consumer.addVertex(x2, y2, z2, color, 1.0F, 0.0F, OverlayTexture.NO_OVERLAY, LightTexture.FULL_BRIGHT,
                0.0F, 0.0F, 1.0F);
        consumer.addVertex(x3, y3, z3, color, 0.0F, 0.0F, OverlayTexture.NO_OVERLAY, LightTexture.FULL_BRIGHT,
                0.0F, 0.0F, 1.0F);
    }

    // ---------------------------------------------------------------- custom item renderers

    /**
     * Wraps the buffer source handed to a custom item renderer, so its geometry also feeds the
     * effects. Returns the original source when the item gets no effects in this call.
     */
    public static MultiBufferSource wrapCustomRenderer(ItemStack stack, ItemDisplayContext context,
            PoseStack poseStack, MultiBufferSource original) {
        activeCapture = null;
        if (IrisCompat.isShadowPass()) {
            return original;
        }
        PhaseContext phaseContext = phaseContextFor(context);
        int level = UpgradeHelper.getLevel(stack);
        if (phaseContext == null || !UpgradeHelper.isUpgradable(stack) || level <= 0) {
            return original;
        }
        // The item origin, used to tell the grip end of the model from the tip.
        Vector3f origin = poseStack.last().pose().transformPosition(new Vector3f(0.5F, 0.5F, 0.5F));
        activeCapture = new CustomCapture(original, phaseContext.types(), phaseContext.flushHand(), Effect.of(level),
                stack, origin);
        return activeCapture;
    }

    /** Called after the custom renderer finished; adds the lightning along the captured shape. */
    public static void finishCustomRenderer() {
        CustomCapture capture = activeCapture;
        activeCapture = null;
        if (capture == null || !capture.recorded) {
            return;
        }
        if (UpgradeGlow.hasItemMist(capture.effect.level())) {
            renderCapturedItemMist(capture);
        }
        if (UpgradeGlow.hasHandAura(capture.effect.level())) {
            renderCapturedHandAura(capture);
        }
        if (capture.effect.lightning()) {
            UpgradeLightning.Frame frame = UpgradeLightning.Frame.fromPoints(capture.points, capture.origin);
            if (frame != null) {
                // Captured vertices are already in view space, so no extra pose is applied.
                renderLightning(capture.types, capture.flushHand, new PoseStack().last(), capture.effect, frame,
                        List.of(), capture.stack);
            }
        }
        markRecorded(capture.effect.level(), capture.flushHand);
    }

    /** Item cloud anchored at the centre of the geometry a custom renderer produced. */
    private static void renderCapturedItemMist(CustomCapture capture) {
        Vector3f center = capturedCenter(capture.points);
        if (center == null) {
            return;
        }
        boolean deferredHandSpace = capture.flushHand && phase == Phase.WORLD;
        Billboard billboard = billboard(deferredHandSpace);
        float half = Math.max(0.05F, capturedRadius(capture.points, center) * ITEM_MIST_SIZE
                * customSizeFactor(capture));
        renderMistCloud(itemMistType(capture.types, capture.flushHand), center, half,
                mistColor(capture.effect, ITEM_MIST_BRIGHTNESS), capture.flushHand, deferredHandSpace,
                capture.effect.millis(),
                itemMistDepthOffset(capture.points, center, billboard, capture.flushHand));
    }

    /** Hand aura anchored at the centre of the geometry a custom renderer produced. */
    private static void renderCapturedHandAura(CustomCapture capture) {
        Vector3f center = capturedCenter(capture.points);
        if (center == null) {
            return;
        }
        float half = Math.max(0.05F, capturedRadius(capture.points, center) * 1.6F / 3.0F
                * customSizeFactor(capture));
        renderHandAura(capture.types, center, half, capture.effect, capture.flushHand,
                capture.flushHand && phase == Phase.WORLD);
    }

    private static Vector3f capturedCenter(List<Vector3f> points) {
        if (points.isEmpty()) {
            return null;
        }
        Vector3f center = new Vector3f();
        for (Vector3f point : points) {
            center.add(point);
        }
        return center.mul(1.0F / points.size());
    }

    private static float capturedRadius(List<Vector3f> points, Vector3f center) {
        float radius = 0.0F;
        for (Vector3f point : points) {
            radius = Math.max(radius, center.distance(point));
        }
        return radius;
    }

    /** The trident model is much larger than a sword, so both mist effects need a smaller factor. */
    private static float customSizeFactor(CustomCapture capture) {
        return capture.stack.is(Items.TRIDENT) ? 0.5F : 1.0F;
    }

    /** Buffer source that mirrors entity-format geometry into the glow, wide and glint buffers. */
    private static final class CustomCapture implements MultiBufferSource {
        private final MultiBufferSource delegate;
        private final UpgradeRenderTypes.PhaseTypes types;
        private final boolean flushHand;
        private final Effect effect;
        private final ItemStack stack;
        private final Vector3f origin;
        private final List<Vector3f> points = new ArrayList<>();
        private final Map<RenderType, VertexConsumer> wrapped = new HashMap<>();
        private boolean recorded;

        private CustomCapture(MultiBufferSource delegate, UpgradeRenderTypes.PhaseTypes types, boolean flushHand,
                Effect effect, ItemStack stack, Vector3f origin) {
            this.delegate = delegate;
            this.types = types;
            this.flushHand = flushHand;
            this.effect = effect;
            this.stack = stack;
            this.origin = origin;
        }

        @Override
        public VertexConsumer getBuffer(RenderType type) {
            if (UpgradeRenderTypes.isVanillaGlint(type)) {
                // The upgrade glint replaces the purple enchantment glint.
                return NoopConsumer.INSTANCE;
            }
            VertexConsumer base = delegate.getBuffer(type);
            if (type.format() != DefaultVertexFormat.NEW_ENTITY) {
                return base;
            }
            Optional<ResourceLocation> texture = UpgradeRenderTypes.textureOf(type);
            if (texture.isEmpty()) {
                return base;
            }
            VertexConsumer mirror = wrapped.computeIfAbsent(type, key -> createMirror(texture.get()));
            recorded = true;
            return VertexMultiConsumer.create(base, mirror);
        }

        private VertexConsumer createMirror(ResourceLocation texture) {
            UpgradeRenderTypes.TexturedTypes textured = UpgradeRenderTypes.textured(false, texture);
            float glow = effect.glowBrightness();
            float glint = effect.glintBrightness();
            List<VertexConsumer> mirrors = new ArrayList<>();
            mirrors.add(new RecolorConsumer(BUFFERS.get(textured.glow(), flushHand, UpgradeEffectBuffers.SILHOUETTE),
                    effect, glow, points));
            if (effect.wide()) {
                mirrors.add(new RecolorConsumer(
                        BUFFERS.get(textured.wide(), flushHand, UpgradeEffectBuffers.SILHOUETTE), effect, glow, null));
            }
            mirrors.add(new RecolorConsumer(BUFFERS.get(textured.glint(), flushHand, UpgradeEffectBuffers.GLINT),
                    effect, glint, null));
            return mirrors.size() == 1 ? mirrors.getFirst()
                    : VertexMultiConsumer.create(mirrors.toArray(VertexConsumer[]::new));
        }
    }

    /** Forwards vertices with a fixed colour and optionally records their positions. */
    private static final class RecolorConsumer implements VertexConsumer {
        private static final int MAX_POINTS = 16384;

        private final VertexConsumer delegate;
        private final int red;
        private final int green;
        private final int blue;
        private final List<Vector3f> points;

        private RecolorConsumer(VertexConsumer delegate, Effect effect, float brightness, List<Vector3f> points) {
            this.delegate = delegate;
            this.red = Math.round(effect.red() * brightness * 255.0F);
            this.green = Math.round(effect.green() * brightness * 255.0F);
            this.blue = Math.round(effect.blue() * brightness * 255.0F);
            this.points = points;
        }

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            delegate.addVertex(x, y, z).setColor(red, green, blue, 255);
            record(x, y, z);
            return this;
        }

        @Override
        public void addVertex(float x, float y, float z, int color, float u, float v, int packedOverlay,
                int packedLight, float normalX, float normalY, float normalZ) {
            delegate.addVertex(x, y, z, FastColor.ARGB32.color(255, red, green, blue), u, v, packedOverlay,
                    packedLight, normalX, normalY, normalZ);
            record(x, y, z);
        }

        @Override
        public VertexConsumer setColor(int r, int g, int b, int a) {
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            delegate.setUv(u, v);
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            delegate.setUv1(u, v);
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            delegate.setUv2(u, v);
            return this;
        }

        @Override
        public VertexConsumer setNormal(float x, float y, float z) {
            delegate.setNormal(x, y, z);
            return this;
        }

        private void record(float x, float y, float z) {
            if (points != null && points.size() < MAX_POINTS) {
                points.add(new Vector3f(x, y, z));
            }
        }
    }

    private enum NoopConsumer implements VertexConsumer {
        INSTANCE;

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            return this;
        }

        @Override
        public VertexConsumer setColor(int r, int g, int b, int a) {
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer setNormal(float x, float y, float z) {
            return this;
        }
    }

    // ---------------------------------------------------------------- shared

    private static void renderLightning(UpgradeRenderTypes.PhaseTypes types, boolean flushHand, PoseStack.Pose pose,
            Effect effect, UpgradeLightning.Frame frame, List<Vector3f> outline, ItemStack stack) {
        UpgradeLightning.render(pose, BUFFERS.get(types.bolt(), flushHand, UpgradeEffectBuffers.BOLT),
                BUFFERS.get(types.boltGlow(), flushHand, UpgradeEffectBuffers.SILHOUETTE), effect.level(),
                effect.color(), frame, outline, System.identityHashCode(stack), effect.millis());
    }

    private static void markRecorded(int level, boolean flushHand) {
        if (phase == Phase.WORLD) {
            if (flushHand) {
                deferredHandRecorded = true;
            } else {
                worldRecorded = true;
            }
        }
        frameDirty = true;
        maxLevelThisFrame = Math.max(maxLevelThisFrame, level);
    }

    private record PhaseContext(UpgradeRenderTypes.PhaseTypes types, boolean flushHand) {}

    private static PhaseContext phaseContextFor(ItemDisplayContext context) {
        if (phase == Phase.WORLD) {
            if (context == ItemDisplayContext.THIRD_PERSON_LEFT_HAND
                    || context == ItemDisplayContext.THIRD_PERSON_RIGHT_HAND
                    || (worldItemPass && context == ItemDisplayContext.FIXED)) {
                return new PhaseContext(UpgradeRenderTypes.WORLD, false);
            }
            if (context == ItemDisplayContext.FIRST_PERSON_LEFT_HAND
                    || context == ItemDisplayContext.FIRST_PERSON_RIGHT_HAND) {
                // A shader pack draws the first-person hand from inside the level pass, while the world
                // phase is still active, so that geometry is recorded as hand geometry but cannot be
                // flushed right away: the pack composites the level afterwards and would overwrite it.
                captureDeferredHandState();
                return new PhaseContext(UpgradeRenderTypes.WORLD, true);
            }
            return null;
        }
        if (phase == Phase.HAND) {
            if (context == ItemDisplayContext.FIRST_PERSON_LEFT_HAND
                    || context == ItemDisplayContext.FIRST_PERSON_RIGHT_HAND) {
                // Use world visuals so first person looks like third person, but flush in the hand pass.
                return new PhaseContext(UpgradeRenderTypes.WORLD, true);
            }
            return null;
        }
        return null;
    }

    /** Remembers the projection and pose of the hand pass a shader pack draws inside the level. */
    private static void captureDeferredHandState() {
        if (deferredHandCaptured) {
            return;
        }
        DEFERRED_HAND_MODELVIEW.set(RenderSystem.getModelViewMatrix());
        DEFERRED_HAND_PROJECTION.set(RenderSystem.getProjectionMatrix());
        deferredHandCaptured = true;
    }

    private static boolean ensurePostChain() {
        Minecraft minecraft = Minecraft.getInstance();
        RenderTarget main = minecraft.getMainRenderTarget();
        if (postChain == null && !postChainFailed) {
            try {
                postChain = new PostChain(minecraft.getTextureManager(), minecraft.getResourceManager(), main,
                        POST_CHAIN_ID);
                chainWidth = -1;
                targetsNeedClear = true;
            } catch (IOException | JsonSyntaxException exception) {
                Himmelsstein.LOGGER.warn("Failed to load upgrade glow post chain {}", POST_CHAIN_ID, exception);
                postChainFailed = true;
                postChain = null;
            }
        }
        if (postChain == null) {
            return false;
        }
        if (chainWidth != main.width || chainHeight != main.height) {
            postChain.resize(main.width, main.height);
            chainWidth = main.width;
            chainHeight = main.height;
            targetsNeedClear = true;
        }
        return true;
    }
}

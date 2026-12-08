package net.tobiasfiller.himmelsstein.client;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import org.joml.Matrix4f;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;
import net.tobiasfiller.himmelsstein.Himmelsstein;
import net.tobiasfiller.himmelsstein.mixin.client.CompositeRenderTypeAccessor;
import net.tobiasfiller.himmelsstein.mixin.client.CompositeStateAccessor;
import net.tobiasfiller.himmelsstein.mixin.client.EmptyTextureStateShardAccessor;

/** Render types of the upgrade effects, one set per phase (world or first-person hand). */
public final class UpgradeRenderTypes {
    public static final ResourceLocation GLOW_SHADER_ID =
            ResourceLocation.fromNamespaceAndPath(Himmelsstein.MODID, "upgrade_glow");
    public static final ResourceLocation GLINT_SHADER_ID =
            ResourceLocation.fromNamespaceAndPath(Himmelsstein.MODID, "upgrade_glint");
    public static final ResourceLocation MIST_SHADER_ID =
            ResourceLocation.fromNamespaceAndPath(Himmelsstein.MODID, "upgrade_mist");
    private static final ResourceLocation GLINT_TEXTURE =
            ResourceLocation.fromNamespaceAndPath(Himmelsstein.MODID, "textures/misc/upgrade_glint_item.png");
    private static final ResourceLocation MIST_TEXTURE =
            ResourceLocation.fromNamespaceAndPath(Himmelsstein.MODID, "textures/misc/upgrade_mist.png");

    // Item sprites cover a tiny part of the block atlas, entity textures span the whole UV range,
    // so custom models need a much smaller glint scale for the same vein size.
    private static final float ATLAS_GLINT_SCALE = 8.0F;
    private static final float CUSTOM_GLINT_SCALE = 0.5F;
    // GUI icons are only 16x16 pixels; a coarser pattern stays readable instead of turning into noise.
    private static final float GUI_GLINT_SCALE = 4.0F;

    private static ShaderInstance glowShader;
    private static ShaderInstance glintShader;
    private static ShaderInstance mistShader;

    /** Render types for baked item models (block atlas) within one phase. */
    public record PhaseTypes(boolean hand, RenderType glow, RenderType wide, RenderType mist, RenderType itemMist,
            RenderType boltGlow, RenderType glint, RenderType bolt) {}

    /** Render types for geometry of custom item renderers that use their own texture. */
    public record TexturedTypes(RenderType glow, RenderType wide, RenderType glint) {}

    private static final RenderStateShard.TransparencyStateShard ADDITIVE = new RenderStateShard.TransparencyStateShard(
            "himmelsstein_additive",
            () -> {
                RenderSystem.enableBlend();
                RenderSystem.blendFunc(GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE);
            },
            () -> {
                RenderSystem.disableBlend();
                RenderSystem.defaultBlendFunc();
            });

    private static final RenderStateShard.ShaderStateShard GLOW_SHADER_STATE =
            new RenderStateShard.ShaderStateShard(() -> glowShader);
    private static final RenderStateShard.ShaderStateShard GLINT_SHADER_STATE =
            new RenderStateShard.ShaderStateShard(() -> glintShader);
    private static final RenderStateShard.ShaderStateShard MIST_SHADER_STATE =
            new RenderStateShard.ShaderStateShard(() -> mistShader);

    public static final PhaseTypes WORLD = createPhase(false);
    public static final PhaseTypes HAND = createPhase(true);

    /**
     * Glint for item icons in GUIs. Drawn through the GUI buffer source, so it is flushed together
     * with the item and stays below later GUI layers (tooltips, dragged stack).
     */
    public static final RenderType GUI_GLINT = glint("glint_gui", InventoryMenu.BLOCK_ATLAS, GUI_GLINT_SCALE,
            RenderStateShard.NO_DEPTH_TEST);

    /**
     * Item cloud of the first-person hand. It is drawn without a depth test: the depth buffer the
     * hand pass leaves behind contains only the held item (the level depth is cleared before it), so
     * a test there would slice the cloud with the item's own surface instead of occluding it with
     * terrain. Shader packs do not even write the hand depth, which is why the two paths differed.
     */
    public static final RenderType FIRST_PERSON_ITEM_MIST =
            mist("item_first_person", true, RenderStateShard.NO_DEPTH_TEST, itemMistOutput(true));

    private static final Map<ResourceLocation, TexturedTypes> WORLD_TEXTURED = new HashMap<>();
    private static final Map<ResourceLocation, TexturedTypes> HAND_TEXTURED = new HashMap<>();

    private UpgradeRenderTypes() {}

    public static void setGlowShader(ShaderInstance shader) {
        glowShader = shader;
    }

    public static void setGlintShader(ShaderInstance shader) {
        glintShader = shader;
    }

    public static void setMistShader(ShaderInstance shader) {
        mistShader = shader;
    }

    public static boolean shadersReady() {
        return glowShader != null && glintShader != null && mistShader != null;
    }

    public static TexturedTypes textured(boolean hand, ResourceLocation texture) {
        Map<ResourceLocation, TexturedTypes> cache = hand ? HAND_TEXTURED : WORLD_TEXTURED;
        return cache.computeIfAbsent(texture, key -> {
            String suffix = (hand ? "hand_" : "world_") + key.getNamespace() + "_" + key.getPath().replace('/', '_');
            return new TexturedTypes(
                    silhouette("glow_" + suffix, key, offscreenDepth(hand), glowOutput(hand)),
                    silhouette("wide_" + suffix, key, offscreenDepth(hand), wideOutput(hand)),
                    glint("glint_" + suffix, key, CUSTOM_GLINT_SCALE, RenderStateShard.LEQUAL_DEPTH_TEST));
        });
    }

    /** The texture a render type samples for its cutout, if it can be determined. */
    public static Optional<ResourceLocation> textureOf(RenderType type) {
        if (type instanceof CompositeRenderTypeAccessor composite) {
            Object state = composite.himmelsstein$state();
            Object texture = ((CompositeStateAccessor) state).himmelsstein$textureState();
            return ((EmptyTextureStateShardAccessor) texture).himmelsstein$cutoutTexture();
        }
        return Optional.empty();
    }

    public static boolean isVanillaGlint(RenderType type) {
        return type == RenderType.glint() || type == RenderType.glintTranslucent() || type == RenderType.entityGlint()
                || type == RenderType.entityGlintDirect() || type == RenderType.armorEntityGlint();
    }

    // ---------------------------------------------------------------- factories

    private static PhaseTypes createPhase(boolean hand) {
        String phase = hand ? "hand" : "world";
        RenderType boltGlow = RenderType.create(name("bolt_glow_" + phase), DefaultVertexFormat.POSITION_COLOR,
                VertexFormat.Mode.QUADS, 1536, false, false,
                RenderType.CompositeState.builder()
                        .setShaderState(RenderStateShard.RENDERTYPE_LIGHTNING_SHADER)
                        .setTransparencyState(RenderStateShard.NO_TRANSPARENCY)
                        // The hand pass copies the item depth into the offscreen targets before
                        // flushing, so bolt glow behind the item is discarded like the direct bolt.
                        .setDepthTestState(RenderStateShard.LEQUAL_DEPTH_TEST)
                        .setCullState(RenderStateShard.NO_CULL)
                        .setWriteMaskState(RenderStateShard.COLOR_WRITE)
                        .setOutputState(glowOutput(hand))
                        .createCompositeState(false));
        RenderType bolt = RenderType.create(name("bolt_" + phase), DefaultVertexFormat.POSITION_COLOR,
                VertexFormat.Mode.QUADS, 1536, false, false,
                RenderType.CompositeState.builder()
                        .setShaderState(RenderStateShard.RENDERTYPE_LIGHTNING_SHADER)
                        .setTransparencyState(RenderStateShard.LIGHTNING_TRANSPARENCY)
                        .setDepthTestState(RenderStateShard.LEQUAL_DEPTH_TEST)
                        .setCullState(RenderStateShard.NO_CULL)
                        .setWriteMaskState(RenderStateShard.COLOR_WRITE)
                        .createCompositeState(false));
        return new PhaseTypes(hand,
                silhouette("glow_" + phase, InventoryMenu.BLOCK_ATLAS, offscreenDepth(hand), glowOutput(hand)),
                silhouette("wide_" + phase, InventoryMenu.BLOCK_ATLAS, offscreenDepth(hand), wideOutput(hand)),
                mist(phase, hand),
                itemMist(phase, hand),
                boltGlow,
                glint("glint_" + phase, InventoryMenu.BLOCK_ATLAS, ATLAS_GLINT_SCALE,
                        RenderStateShard.LEQUAL_DEPTH_TEST),
                bolt);
    }

    /**
     * Soft cloud quads for the misty hand aura. Own shader so the texture's alpha fades the glow
     * instead of being flattened to a hard silhouette; the post chain blurs the result.
     */
    private static RenderType mist(String phase, boolean hand) {
        return mist(phase, hand, mistOutput(hand));
    }

    /** Same cloud, but in its own target so the item silhouette mask leaves it intact. */
    private static RenderType itemMist(String phase, boolean hand) {
        return mist("item_" + phase, hand, itemMistOutput(hand));
    }

    private static RenderType mist(String suffix, boolean hand, RenderStateShard.OutputStateShard output) {
        return mist(suffix, hand, offscreenDepth(hand), output);
    }

    private static RenderType mist(String suffix, boolean hand,
            RenderStateShard.DepthTestStateShard depthTest, RenderStateShard.OutputStateShard output) {
        return RenderType.create(name("mist_" + suffix), DefaultVertexFormat.NEW_ENTITY, VertexFormat.Mode.QUADS,
                1536, false, false,
                RenderType.CompositeState.builder()
                        .setShaderState(MIST_SHADER_STATE)
                        .setTextureState(new RenderStateShard.TextureStateShard(MIST_TEXTURE, true, false))
                        .setTransparencyState(RenderStateShard.NO_TRANSPARENCY)
                        .setDepthTestState(depthTest)
                        .setCullState(RenderStateShard.NO_CULL)
                        .setWriteMaskState(RenderStateShard.COLOR_WRITE)
                        .setOutputState(output)
                        .createCompositeState(false));
    }

    /**
     * World-style depth for the effects so first-person looks like third person. The item cloud of
     * the hand opts out via {@link #FIRST_PERSON_ITEM_MIST}.
     */
    private static RenderStateShard.DepthTestStateShard offscreenDepth(boolean hand) {
        return RenderStateShard.LEQUAL_DEPTH_TEST;
    }

    private static RenderStateShard.OutputStateShard glowOutput(boolean hand) {
        return output("glow_" + (hand ? "hand" : "world"), UpgradeGlowRenderer::glowTarget);
    }

    private static RenderStateShard.OutputStateShard wideOutput(boolean hand) {
        return output("wide_" + (hand ? "hand" : "world"), UpgradeGlowRenderer::wideTarget);
    }

    private static RenderStateShard.OutputStateShard mistOutput(boolean hand) {
        return output("mist_" + (hand ? "hand" : "world"), UpgradeGlowRenderer::mistTarget);
    }

    private static RenderStateShard.OutputStateShard itemMistOutput(boolean hand) {
        return output("item_mist_" + (hand ? "hand" : "world"), UpgradeGlowRenderer::itemMistTarget);
    }

    private static RenderType silhouette(String suffix, ResourceLocation texture,
            RenderStateShard.DepthTestStateShard depthTest, RenderStateShard.OutputStateShard output) {
        return RenderType.create(name(suffix), DefaultVertexFormat.NEW_ENTITY, VertexFormat.Mode.QUADS, 1536, false,
                false,
                RenderType.CompositeState.builder()
                        .setShaderState(GLOW_SHADER_STATE)
                        .setTextureState(new RenderStateShard.TextureStateShard(texture, false, false))
                        .setTransparencyState(RenderStateShard.NO_TRANSPARENCY)
                        .setDepthTestState(depthTest)
                        .setCullState(RenderStateShard.NO_CULL)
                        .setWriteMaskState(RenderStateShard.COLOR_WRITE)
                        .setOutputState(output)
                        .createCompositeState(false));
    }

    private static RenderType glint(String suffix, ResourceLocation texture, float scale,
            RenderStateShard.DepthTestStateShard depthTest) {
        // Two overlaid glint layers, running against the vanilla glint direction at different angles.
        RenderStateShard.TexturingStateShard texturing = new RenderStateShard.TexturingStateShard(
                name(suffix + "_texturing"), () -> setupGlintTexturing(scale), () -> {});
        return RenderType.create(name(suffix), DefaultVertexFormat.NEW_ENTITY, VertexFormat.Mode.QUADS, 1536, false,
                false,
                RenderType.CompositeState.builder()
                        .setShaderState(GLINT_SHADER_STATE)
                        .setTextureState(RenderStateShard.MultiTextureStateShard.builder()
                                .add(texture, false, false)
                                .add(GLINT_TEXTURE, true, false)
                                .build())
                        .setTexturingState(texturing)
                        .setTransparencyState(ADDITIVE)
                        .setDepthTestState(depthTest)
                        .setCullState(RenderStateShard.NO_CULL)
                        .setWriteMaskState(RenderStateShard.COLOR_WRITE)
                        .createCompositeState(false));
    }

    private static RenderStateShard.OutputStateShard output(String suffix, Supplier<RenderTarget> target) {
        return new RenderStateShard.OutputStateShard(
                name(suffix + "_target"),
                () -> {
                    RenderTarget renderTarget = target.get();
                    if (renderTarget != null) {
                        renderTarget.bindWrite(false);
                    }
                },
                () -> Minecraft.getInstance().getMainRenderTarget().bindWrite(false));
    }

    private static String name(String suffix) {
        return Himmelsstein.MODID + "_upgrade_" + suffix;
    }

    private static void setupGlintTexturing(float scale) {
        if (glintShader == null) {
            return;
        }
        long time = (long) (Util.getMillis() * Minecraft.getInstance().options.glintSpeed().get() * 8.0D);
        float a = (time % 110000L) / 110000.0F;
        float b = (time % 30000L) / 30000.0F;
        float c = (time % 70000L) / 70000.0F;
        float d = (time % 45000L) / 45000.0F;
        Matrix4f first = new Matrix4f().translation(a, -b, 0.0F).rotateZ((float) (-Math.PI / 18)).scale(scale);
        Matrix4f second = new Matrix4f().translation(-d, -c, 0.0F).rotateZ((float) (-5 * Math.PI / 18))
                .scale(scale * 0.75F);
        glintShader.safeGetUniform("GlintMat1").set(first);
        glintShader.safeGetUniform("GlintMat2").set(second);
    }
}

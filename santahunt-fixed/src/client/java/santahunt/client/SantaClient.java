package santahunt.client;

import net.fabricmc.api.ClientModInitializer;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.registries.BuiltInClientRegistries;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.EntityRenderers;
import net.minecraft.client.renderer.entity.HumanoidMobRenderer;
import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
import net.minecraft.resources.Identifier;
import santahunt.SantaEntity;
import santahunt.SantaMod;

public class SantaClient implements ClientModInitializer {
    private static final Identifier SKIN =
            Identifier.fromNamespaceAndPath(SantaMod.ID, "textures/entity/santa.png");

    @Override
    public void onInitializeClient() {
        EntityRenderers.register(BuiltInClientRegistries.ENTITY_RENDERER, SantaMod.SANTA, Renderer::new);
    }

    static class Renderer extends HumanoidMobRenderer<SantaEntity, HumanoidRenderState, HumanoidModel<HumanoidRenderState>> {
        Renderer(EntityRendererProvider.Context context) {
            super(context, new HumanoidModel<>(context.bakeLayer(ModelLayers.PLAYER)), 0.5f);
        }

        @Override public HumanoidRenderState createRenderState() { return new HumanoidRenderState(); }
        @Override public Identifier getTextureLocation(HumanoidRenderState state) { return SKIN; }
    }
}

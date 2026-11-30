package dev.dpdevtools.client.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 26.2 起 {@code Minecraft#getMainRenderTarget()} 被移除，主渲染目标只剩下
 * {@code GameRenderer#mainRenderTarget} 这个私有字段，且全客户端没有公开 getter
 * （截图接口需要用它），因此用 Accessor 暴露出来。
 */
@Mixin(GameRenderer.class)
public interface GameRendererAccessor {

    @Accessor("mainRenderTarget")
    RenderTarget dpDevTools$getMainRenderTarget();
}

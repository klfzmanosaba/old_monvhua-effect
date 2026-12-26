package cn.blockforge.generated.modc6a83298.client;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.particle.SpriteSet;
import net.minecraft.client.particle.TextureSheetParticle;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.util.Mth;

/**
 * 灵魂疗愈（能力五）的蓝色四芒粒子。
 *
 * 使用 textures/particle/soul_heal_particle.png，缓慢上浮并在寿命内淡出；
 * 贴图本身的淡蓝色保持不变。
 */
public final class SoulHealParticle extends TextureSheetParticle {
    private final SpriteSet sprites;

    private SoulHealParticle(ClientLevel level, double x, double y, double z,
                             double xSpeed, double ySpeed, double zSpeed, SpriteSet sprites) {
        super(level, x, y, z, xSpeed, ySpeed, zSpeed);
        this.sprites = sprites;
        this.pickSprite(sprites);
        this.setSize(0.02F, 0.02F);
        this.quadSize = 0.22F * (0.75F + this.random.nextFloat() * 0.4F);
        this.xd *= 0.01D;
        this.zd *= 0.01D;
        this.yd = 0.008D + this.random.nextDouble() * 0.015D;
        this.lifetime = 30 + this.random.nextInt(18);
        this.friction = 0.96F;
        this.hasPhysics = false;
    }

    @Override
    public void tick() {
        super.tick();
        this.setAlpha(Mth.clamp(1.0F - (float) this.age / (float) this.lifetime, 0.0F, 1.0F));
    }

    @Override
    public ParticleRenderType getRenderType() {
        return ParticleRenderType.PARTICLE_SHEET_TRANSLUCENT;
    }

    public static final class Provider implements ParticleProvider<SimpleParticleType> {
        private final SpriteSet sprites;

        public Provider(SpriteSet sprites) {
            this.sprites = sprites;
        }

        @Override
        public Particle createParticle(SimpleParticleType type, ClientLevel level,
                                       double x, double y, double z,
                                       double xSpeed, double ySpeed, double zSpeed) {
            return new SoulHealParticle(level, x, y, z, xSpeed, ySpeed, zSpeed, this.sprites);
        }
    }
}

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
 * 治疗（能力二）的绿色四芒粒子。
 *
 * 保留原 Happy Villager 那种轻飘、缓慢散开的手感，只把贴图换成
 * textures/particle/heal_particle.png；不额外做绿色染色，保证贴图原色不变。
 */
public final class HealParticle extends TextureSheetParticle {
    private final SpriteSet sprites;

    private HealParticle(ClientLevel level, double x, double y, double z,
                         double xSpeed, double ySpeed, double zSpeed, SpriteSet sprites) {
        super(level, x, y, z, xSpeed, ySpeed, zSpeed);
        this.sprites = sprites;
        this.pickSprite(sprites);
        this.setSize(0.02F, 0.02F);
        this.quadSize = 0.18F * (0.7F + this.random.nextFloat() * 0.5F);
        this.xd *= 0.02D;
        this.yd *= 0.02D;
        this.zd *= 0.02D;
        this.yd += 0.004D;
        this.lifetime = 20 + this.random.nextInt(16);
        this.friction = 0.98F;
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
            return new HealParticle(level, x, y, z, xSpeed, ySpeed, zSpeed, this.sprites);
        }
    }
}

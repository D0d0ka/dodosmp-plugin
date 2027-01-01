package dodo.dodosmpplugin;

import dodo.dodosmpplugin.command.DodoCommand;
import dodo.dodosmpplugin.command.WorldBorderCommand;
import dodo.dodosmpplugin.command.PregenerationCommand;
import dodo.dodosmpplugin.feature.CheaperGoldenAppleFeature;
import dodo.dodosmpplugin.feature.CraftableGodAppleFeature;
import dodo.dodosmpplugin.feature.VodkaFeature;
import dodo.dodosmpplugin.feature.JoinMessageFeature;
import dodo.dodosmpplugin.feature.RulesFeature;
import dodo.dodosmpplugin.feature.ScytheFeature;
import dodo.dodosmpplugin.feature.AntiXrayFeature;
import dodo.dodosmpplugin.feature.AntiCheatFeature;
import dodo.dodosmpplugin.feature.HealthIndicatorFeature;
import dodo.dodosmpplugin.feature.CombatLogFeature;
import dodo.dodosmpplugin.feature.FishingStasisFeature;
import dodo.dodosmpplugin.feature.OptimizationFeature;
import dodo.dodosmpplugin.feature.ShopFeature;
import dodo.dodosmpplugin.feature.BotFeature;
import dodo.dodosmpplugin.feature.FarlandsFeature;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * DodoSMP Mod — serveri-poolne plugin SMP serveri lisafunktsioonide jaoks.
 * Uue feature'i lisamiseks: loo uus klass mis implementeerib DodoFeature,
 * seejärel lisa see FEATURES listi siia faili.
 */
public class DodosmpPlugin implements ModInitializer {

    public static final String MOD_ID = "dodosmp-plugin";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitialize() {
        LOGGER.info("[DodoSMP] Plugin laaditakse...");

        // Laadi config fail (loob vaikimisi faili, kui seda ei ole)
        DodoConfig config = DodoConfig.getInstance();

        // Kõik feature'id — lisamiseks lisa siia uus rida
        List<DodoFeature> features = List.of(
                new VodkaFeature(),
                new CheaperGoldenAppleFeature(),
                new CraftableGodAppleFeature(),
                new JoinMessageFeature(),
                new RulesFeature(),
                new ScytheFeature(),
                new AntiXrayFeature(),
                new AntiCheatFeature(),
                new HealthIndicatorFeature(),
                new CombatLogFeature(),
                new FishingStasisFeature(),
                new OptimizationFeature(),
                new ShopFeature(),
                new BotFeature(),
                new FarlandsFeature()
        );

        // Registreeri kõik feature'id (igaüks kontrollib ise, kas on config-is lubatud)
        features.forEach(DodoFeature::register);
        WorldBorderCommand.registerEvents();
        PregenerationCommand.registerEvents();

        // Registreeri /dodosmpplugin käsk
        CommandRegistrationCallback.EVENT.register(
                (dispatcher, buildContext, selection) ->
                        DodoCommand.register(dispatcher, buildContext, selection, features)
        );

        LOGGER.info("[DodoSMP] Plugin edukalt laaditud. {} feature(t) registreeritud.", features.size());
    }

    public static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(MOD_ID, path);
    }
}

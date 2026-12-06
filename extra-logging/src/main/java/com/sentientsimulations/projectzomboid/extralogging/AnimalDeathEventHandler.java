package com.sentientsimulations.projectzomboid.extralogging;

import static io.pzstorm.storm.logging.StormLogger.LOGGER;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentientsimulations.projectzomboid.extralogging.models.AnimalDeathLog;
import io.pzstorm.storm.animal.AnimalDeathCause;
import io.pzstorm.storm.animal.AnimalDeathCauses;
import io.pzstorm.storm.animal.AnimalFatalDrop;
import java.util.ArrayList;
import java.util.StringJoiner;
import zombie.GameTime;
import zombie.characters.IsoGameCharacter;
import zombie.characters.IsoPlayer;
import zombie.characters.animals.IsoAnimal;
import zombie.characters.animals.behavior.BaseAnimalBehavior;
import zombie.characters.animals.datas.AnimalBreed;
import zombie.characters.animals.datas.AnimalData;
import zombie.iso.IsoGridSquare;
import zombie.iso.areas.DesignationZoneAnimal;
import zombie.iso.objects.IsoHutch;

/**
 * Logs {@code OnAnimalDeath}. Animals never reach {@link DeathEventHandler}: {@code IsoAnimal}
 * extends {@code IsoPlayer}, but Storm's death trigger tests for animals before players, so they
 * arrive as their own event with a player-shaped payload that does not apply (no username, traits
 * or perks) and livestock-specific state that does. The cause comes from Storm's verdict on the
 * event; this class only maps it onto the log's cause strings.
 */
public class AnimalDeathEventHandler {

    private static final String SEPARATOR =
            "================================================================================";
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private static final long GAME_MILLIS_PER_HOUR = 3600000L;

    private static final org.slf4j.Logger logger = ExtraLoggerFactory.createLogger("animal-deaths");
    private static final org.slf4j.Logger jsonLogger =
            ExtraLoggerFactory.createLogger("animal-deaths", "json");

    public static void onAnimalDeath(IsoAnimal animal, AnimalDeathCauses.Verdict verdict) {
        try {
            AnimalDeathLog log = buildLog(animal, verdict);
            writeDeathEntry(log);
            jsonLogger.info(OBJECT_MAPPER.writeValueAsString(log));
            LOGGER.debug(
                    "Logged death of animal: {} ({})", log.getAnimalType(), log.getDeathCause());
        } catch (Exception e) {
            LOGGER.error("Failed to log death for animal: {}", describe(animal), e);
        }
    }

    private static AnimalDeathLog buildLog(IsoAnimal animal, AnimalDeathCauses.Verdict verdict) {
        AnimalDeathLog log = new AnimalDeathLog();

        AnimalData data = animal.getData();

        log.setAnimalId(animal.getAnimalID());
        log.setAnimalType(animal.getAnimalType());
        log.setBreed(breedName(data));
        log.setCustomName(animal.getCustomName());
        log.setFemale(animal.isFemale());
        log.setWild(animal.isWild());
        log.setBaby(animal.isBaby());
        log.setGeriatric(animal.isGeriatric());
        if (data != null) {
            log.setAge(data.getAge());
            log.setWeight(data.getWeight());
        }
        log.setMeatRatio(animal.getMeatRatio());

        appendDeathCause(log, animal, verdict);

        log.setX(animal.getX());
        log.setY(animal.getY());
        log.setZ(animal.getZ());

        log.setHealth(animal.getHealth());
        log.setHunger(animal.getHunger());
        log.setThirst(animal.getThirst());
        log.setStress(animal.getStress());
        log.setHoursSurvived(animal.getHoursSurvived());

        log.setRoadKill(animal.isRoadKill());
        log.setOnFire(animal.isOnFire());
        log.setOnHook(animal.isOnHook());
        BaseAnimalBehavior behavior = animal.getBehavior();
        if (behavior != null) {
            log.setWildAndHurt(behavior.isWildAndHurt());
        }
        if (data != null) {
            log.setGeriatricPercentage(data.getGeriatricPercentage());
            if (data.canHaveMilk()) {
                log.setMilkQuantity(data.getMilkQuantity());
                log.setMaxMilk(data.getMaxMilk());
            }
        }

        IsoHutch hutch = animal.getHutch();
        if (hutch != null) {
            IsoGridSquare square = hutch.getSquare();
            if (square != null) {
                log.setHutchX(square.getX());
                log.setHutchY(square.getY());
                log.setHutchZ(square.getZ());
            }
            log.setNestBoxIndex(animal.getNestBoxIndex());
        }

        DesignationZoneAnimal zone = animal.getDZone();
        if (zone != null) {
            log.setZoneName(zone.getName());
            log.setZoneId(zone.getId());
        }

        if (!animal.geneticDisorder.isEmpty()) {
            log.setGeneticDisorders(new ArrayList<>(animal.geneticDisorder));
        }

        return log;
    }

    private static void appendDeathCause(
            AnimalDeathLog log, IsoAnimal animal, AnimalDeathCauses.Verdict verdict) {
        log.setGameHoursSinceLastAttack(gameHoursSinceLastAttack(animal));
        appendFatalDrop(log, verdict.fatalDrop());
        log.setDeathCause(causeName(verdict.cause()));

        IsoGameCharacter killer = verdict.killer();
        switch (verdict.cause()) {
            case ANIMAL -> {
                log.setKillerType("Animal");
                if (killer instanceof IsoAnimal killerAnimal) {
                    log.setKillerAnimalType(killerAnimal.getAnimalType());
                }
            }
            case ZOMBIE -> log.setKillerType("Zombie");
            case PLAYER, VEHICLE -> {
                if (killer instanceof IsoPlayer killerPlayer) {
                    log.setKillerType("Player");
                    log.setKillerUsername(killerPlayer.getUsername());
                    log.setKillerSteamId(killerPlayer.getSteamID());
                }
            }
            case META_PREDATOR -> log.setKillerType("MetaPredator");
            default -> {
                if (killer != null) {
                    log.setKillerType(killer.getClass().getSimpleName());
                }
            }
        }
    }

    static String causeName(AnimalDeathCause cause) {
        return switch (cause) {
            case PLAYER -> "Player";
            case ZOMBIE -> "Zombie";
            case ANIMAL -> "Animal";
            case VEHICLE -> "Vehicle";
            case VEHICLE_CRASH -> "VehicleCrash";
            case FIRE -> "Fire";
            case META_PREDATOR -> "MetaPredator";
            case NOT_MILKED -> "MilkOverfill";
            case STARVATION -> "Starvation";
            case THIRST -> "Dehydration";
            case OLD_AGE -> "OldAge";
            case DIRTY_COOP -> "HutchNeglect";
            case WILD_WOUNDED -> "WildWounded";
            case DIED_AT_BIRTH -> "DiedAtBirth";
            case LUA_SCRIPT -> "LuaScript";
            case SPAWNED_DEAD -> "SpawnedDead";
            case LOADED_DEAD -> "LoadedDead";
            case CORPSE_REMATERIALIZED -> "CorpseRematerialized";
            case UNKNOWN -> "Unknown";
        };
    }

    private static void appendFatalDrop(AnimalDeathLog log, AnimalFatalDrop drop) {
        if (drop == null) {
            return;
        }
        log.setFatalDropSite(drop.site());
        log.setFatalDropPath(drop.path());
        log.setFatalDropHealthBefore(drop.healthBefore());
        log.setFatalDropHunger(drop.hunger());
        log.setFatalDropThirst(drop.thirst());
        log.setFatalDropDuringMetaCatchUp(drop.duringMetaCatchUp());
    }

    private static Double gameHoursSinceLastAttack(IsoAnimal animal) {
        if (animal.attackedTimer <= 0L) {
            return null;
        }
        long now = GameTime.getInstance().getCalender().getTimeInMillis();
        return (now - animal.attackedTimer) / (double) GAME_MILLIS_PER_HOUR;
    }

    private static String breedName(AnimalData data) {
        if (data == null) {
            return null;
        }
        AnimalBreed breed = data.getBreed();
        return breed == null ? null : breed.getName();
    }

    private static void writeDeathEntry(AnimalDeathLog log) {
        logger.info("{}\n{}\n{}\n{}", SEPARATOR, formatHeader(log), SEPARATOR, formatBody(log));
    }

    private static String formatHeader(AnimalDeathLog log) {
        String name = log.getCustomName();
        String descriptor =
                log.getBreed() == null
                        ? log.getAnimalType()
                        : log.getBreed() + " " + log.getAnimalType();
        return String.format(
                "Death of %s (id %s)",
                name == null || name.isEmpty() ? descriptor : name + " the " + descriptor,
                log.getAnimalId());
    }

    private static String formatBody(AnimalDeathLog log) {
        StringBuilder sb = new StringBuilder();

        field(sb, "Type", log.getAnimalType());
        field(sb, "Breed", log.getBreed());
        field(sb, "Custom Name", log.getCustomName());
        field(sb, "Sex", Boolean.TRUE.equals(log.getFemale()) ? "Female" : "Male");
        field(sb, "Wild", String.valueOf(log.getWild()));
        field(sb, "Age", String.format("%s days%s", log.getAge(), lifeStage(log)));
        field(sb, "Weight", format(log.getWeight()));

        field(sb, "Death Cause", formatKiller(log));
        field(
                sb,
                "Position",
                String.format("(%.1f, %.1f, %.1f)", log.getX(), log.getY(), log.getZ()));

        sb.append("\n--- Condition ---\n");
        field(sb, "Health", format(log.getHealth()));
        field(sb, "Hunger", format(log.getHunger()));
        field(sb, "Thirst", format(log.getThirst()));
        field(sb, "Stress", format(log.getStress()));
        field(sb, "Hours Survived", String.format("%.1f", log.getHoursSurvived()));
        field(sb, "Age Fraction", format(log.getGeriatricPercentage()));
        if (log.getMilkQuantity() != null) {
            field(
                    sb,
                    "Milk",
                    String.format(
                            "%s / %s", format(log.getMilkQuantity()), format(log.getMaxMilk())));
        }
        if (log.getGameHoursSinceLastAttack() != null) {
            field(
                    sb,
                    "Last Attack",
                    String.format("%.1f game hours ago", log.getGameHoursSinceLastAttack()));
        }

        sb.append("\n--- Fatal Health Drop ---\n");
        if (log.getFatalDropSite() == null) {
            field(sb, "Site", "none recorded");
        } else {
            field(sb, "Site", log.getFatalDropSite());
            field(sb, "Health Before", String.format("%.4f", log.getFatalDropHealthBefore()));
            field(
                    sb,
                    "Hunger/Thirst",
                    String.format(
                            "%s / %s",
                            format(log.getFatalDropHunger()), format(log.getFatalDropThirst())));
            field(
                    sb,
                    "Meta Catch-up",
                    Boolean.TRUE.equals(log.getFatalDropDuringMetaCatchUp()) ? "yes" : "no");
            field(sb, "Path", log.getFatalDropPath());
        }

        sb.append("\n--- Home ---\n");
        if (log.getHutchX() != null) {
            field(
                    sb,
                    "Hutch",
                    String.format(
                            "(%d, %d, %d) nest box %d",
                            log.getHutchX(),
                            log.getHutchY(),
                            log.getHutchZ(),
                            log.getNestBoxIndex()));
        } else {
            field(sb, "Hutch", "none");
        }
        field(sb, "Zone", log.getZoneName() == null ? "none" : log.getZoneName());

        if (log.getGeneticDisorders() != null) {
            StringJoiner joiner = new StringJoiner(", ");
            for (String disorder : log.getGeneticDisorders()) {
                joiner.add(disorder);
            }
            sb.append("\n--- Genetic Disorders ---\n");
            sb.append("{ ").append(joiner).append(" }\n");
        }

        return sb.toString();
    }

    private static String formatKiller(AnimalDeathLog log) {
        if (log.getKillerUsername() != null) {
            return "Killed by player: " + log.getKillerUsername();
        }
        if (log.getKillerAnimalType() != null) {
            return "Killed by animal: " + log.getKillerAnimalType();
        }
        return log.getDeathCause();
    }

    private static String lifeStage(AnimalDeathLog log) {
        if (Boolean.TRUE.equals(log.getBaby())) {
            return " (baby)";
        }
        if (Boolean.TRUE.equals(log.getGeriatric())) {
            return " (geriatric)";
        }
        return "";
    }

    private static String describe(IsoAnimal animal) {
        try {
            return animal.getAnimalType() + "#" + animal.getAnimalID();
        } catch (Exception e) {
            return String.valueOf(animal);
        }
    }

    private static String format(Float value) {
        return value == null ? "n/a" : String.format("%.2f", value);
    }

    private static void field(StringBuilder sb, String label, String value) {
        sb.append(String.format("%-16s%s%n", label + ":", value));
    }
}

package com.sentientsimulations.projectzomboid.guspuffyatfpatches.advice;

import com.sentientsimulations.projectzomboid.guspuffyatfpatches.DrugStateUploadGuard;
import java.util.Map;
import net.bytebuddy.asm.Advice;
import zombie.characters.IsoPlayer;
import zombie.network.fields.MovingObject;

public class DrugStateUploadGuardAdvice {

    @Advice.OnMethodEnter(suppress = Throwable.class)
    public static Map<IsoPlayer, Map<String, Object>> onEnter(
            @Advice.Argument(1) Object connection) {
        return DrugStateUploadGuard.capture(connection);
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
    public static void onExit(
            @Advice.Enter Map<IsoPlayer, Map<String, Object>> captured,
            @Advice.FieldValue("movingObject") MovingObject movingObject) {
        DrugStateUploadGuard.restore(captured, movingObject.getObject());
    }
}

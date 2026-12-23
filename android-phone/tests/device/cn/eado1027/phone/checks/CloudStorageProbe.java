package cn.eado1027.phone.checks;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.os.Bundle;
import cn.eado1027.phone.CloudVehicleClientChecks;
import cn.eado1027.phone.CloudAirProtocolChecks;
import cn.eado1027.phone.VehicleCloseSequenceChecks;
import cn.eado1027.phone.CloudCameraProtocolChecks;
import cn.eado1027.phone.AirTargetStoreChecks;
import cn.eado1027.phone.CloudVehicleStatusChecks;
import cn.eado1027.phone.VehicleSceneStateChecks;
import cn.eado1027.phone.VehicleStatusCacheChecks;
import cn.eado1027.phone.CameraPhotoGroupsChecks;

/** Executes the offline suite in an isolated UID without Internet permission. */
public final class CloudStorageProbe extends Instrumentation {
    private String captureStage = "before";
    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        if (args != null) captureStage = args.getString("capture_stage", "before");
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            Context context = getTargetContext();
            if (!context.getPackageName().equals("cn.eado1027.phone.offlinechecks"))
                throw new AssertionError("isolated test sandbox required");
            cn.eado1027.phone.OwnerFeatureChecks.main(new String[0]);
            String client = CloudVehicleClientChecks.run(context);
            String vehicleStatus = CloudVehicleStatusChecks.run(context);
            String vehicleScene = VehicleSceneStateChecks.run();
            String vehicleCache = VehicleStatusCacheChecks.run(context);
            CloudAirProtocolChecks.main(new String[0]);
            String closeSequence = VehicleCloseSequenceChecks.run();
            String camera = CloudCameraProtocolChecks.run(context);
            String cameraGroups = CameraPhotoGroupsChecks.run();
            String airTarget = AirTargetStoreChecks.run(context);
            String startup = StartupFlowChecks.run(this);
            String temperatureUi = AirTemperatureUiChecks.run(this, captureStage);
            result.putString("stream", client + "; " + vehicleStatus + "; " + vehicleScene + "; " + vehicleCache + "; air protocol checks passed; " + closeSequence + "; " + camera + "; " + cameraGroups + "; " + airTarget + "; " + startup + "; " + temperatureUi + "; isolated sandbox; no Internet permission\n");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable failure) {
            result.putString("stream", "Offline checks failed: " + failure.getClass().getSimpleName() + ": " + failure.getMessage() + "\n");
            finish(Activity.RESULT_CANCELED, result);
        }
    }
}

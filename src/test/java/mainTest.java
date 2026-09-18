import com.projectt48.logFacility.LogAPI;
import com.projectt48.logFacility.fonction.logFacility;
import com.projectt48.logFacility.fonction.sqlDParam;
import com.projectt48.logFacility.model.modelPref;

import java.util.logging.Level;

public class mainTest {

    public static void main(String[] args) {
        LogAPI.setIdApp("test");
        LogAPI.savePreferences("test",new modelPref("test",null,null,null),true);
        for (int i = 0; i < 200000; i++) {
            LogAPI.error("test", "test-"+i);
            LogAPI.info("test", "test-"+i);

            LogAPI.warn("test", "test-"+i);
        }
    }
}

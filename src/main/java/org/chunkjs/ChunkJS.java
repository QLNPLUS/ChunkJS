package org.chunkjs;

//? if neoforge {
/*import net.neoforged.fml.common.Mod;
*///?} else {
import net.minecraftforge.fml.common.Mod;
//?}
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chunkjs.jobs.ChunkJSJobs;

@Mod("chunkjs")
public class ChunkJS {
    public static final String MOD_ID = "chunkjs";
    public static final Logger LOGGER = LogManager.getLogger(MOD_ID);

    public ChunkJS() {
        LOGGER.info("ChunkJS loaded - MCA region file manipulation for KubeJS");
//? if forge {
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener(ChunkJSJobs::onServerTick);
//?} else {
        /*net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(ChunkJSJobs::onServerTick);
*///?}
    }
}

package org.chunkjs.plugin;

import dev.latvian.mods.kubejs.KubeJSPlugin;
import dev.latvian.mods.kubejs.script.BindingsEvent;
import org.chunkjs.wrapper.ChunkJSWrapper;

public class ChunkJSPlugin extends KubeJSPlugin {

    @Override
    public void registerBindings(BindingsEvent event) {
        event.add("ChunkJS", ChunkJSWrapper.class);
    }
}

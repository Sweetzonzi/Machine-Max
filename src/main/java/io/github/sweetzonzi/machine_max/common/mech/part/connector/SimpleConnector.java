package io.github.sweetzonzi.machine_max.common.mech.part.connector;

import com.jme3.math.Transform;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.connector.ConnectorAttr;

public class SimpleConnector extends AbstractConnector{
    public SimpleConnector(String name, ConnectorAttr attr, SubPart subPart, Transform childPartTransform) {
        super(name, attr, subPart, childPartTransform);
    }
}

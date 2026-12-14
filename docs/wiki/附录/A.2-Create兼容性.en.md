# A.2 Create Compatibility

MachineMax and Create currently have **limited compatibility**. For players, you can understand it as: some contraptions can coexist with MachineMax vehicles or have basic interaction with them, but this does not mean that every piece of Create addon content has been adapted.

This page mainly explains the compatibility scope that is currently settled, and the content that is not supported for now.

## Current Compatibility Scope

Currently, MachineMax vehicles can make physical contact and collide with some of Create's contraptions. This means that in some common scenarios, Create devices and MachineMax vehicles can appear in the same world at the same time without directly conflicting because of the basic loading relationship.

This compatibility, however, should mainly be understood as "basic interaction already exists", not as "all Create moving entities have been specially adapted". If your modpack's gameplay depends heavily on complex contraptions, it is still recommended to run scenario tests before playing in earnest.

## Content Explicitly Not Supported

The following content is currently outside the supported scope, and needs particular attention when used.

### Create Trains

The **Create train system is currently not supported**.

More specifically, MachineMax currently **will not collide normally with Create trains**. Players should not expect the following behaviors to work:

- reliable entity collision between MachineMax vehicles and trains
- full physical blocking of MachineMax vehicles by trains
- using collisions between trains and vehicles to implement stable gameplay mechanics

If your gameplay depends on trains ramming, blocking, pushing, or physical interaction on tracks, then mixing MachineMax vehicles with Create trains is not recommended for now.

### Aeronautics Addon / Sable Physics Structures

The **Aeronautics addon / Sable physics structures are currently not supported**.

This part has **not been specially tested**, nor has any **compatibility logic been written**. So in actual play the result is usually undetermined:

- With good luck, the two sides may simply **not collide**, passing through each other or having no effect on each other.
- With bad luck, **errors, abnormal behavior, or even a direct crash** may occur.

In other words, at this stage such structures should not be treated as usable compatibility targets, and it is not recommended to put them into a live save or server environment directly.

## Recommendations

If you are just an ordinary player, the safest approach is:

- Understand MachineMax's compatibility with Create as "partially supported"; do not assume that all moving structures can interact normally.
- When you run into the train system, treat it as "no collision" by default.
- When you run into the Aeronautics addon / Sable physics structures, treat them as "not compatible, crash risk exists" by default.

If you are a modpack author or server administrator, it is better to test the following scenarios separately before release:

- How MachineMax vehicles behave when approaching or passing through Create trains
- The stability of MachineMax vehicles when touching Aeronautics addon / Sable physics structures
- Whether additional problems appear when multiple players load the relevant areas at the same time

At this stage, MachineMax's compatibility with Create is still focused on basic coexistence and interaction with some contraptions, not on fully covering every derived system. For players, the most important thing is to know in advance which content "can be tried" and which content "should not be relied on for now".

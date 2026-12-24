package com.igrium.worldexport.entity;

import com.igrium.worldexport.anim.AnimationCurve;
import com.igrium.worldexport.mesh.postprocess.MeshUtils;
import com.igrium.worldexport.mesh.vertex.ObjVertexConsumer;
import com.igrium.worldexport.mixin.AccessorModelPart;
import de.javagl.obj.Obj;
import net.minecraft.client.model.geom.ModelPart;
import org.joml.Matrix3f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

public class ModelParts {

    private static final Vector3f ZERO_SCALE = new Vector3f(0f, 0f, 0f);

    /**
     * Capture the complete pose of a model part and its children.
     *
     * @param part      Root part to capture.
     * @param rootName  Name of the root part.
     * @param format    Curve format to use.
     * @param capture   Entity capture to add frame to.
     * @param tick      Tick index in the capture.
     * @param recursive If true, also capture the part's children.
     * @apiNote Child transforms are captured relative to the immediate parent; <em>not</em> the root.
     * This works under the assumption that the child parts will be parented in the replay file.
     */
    public static void captureModelPose(ModelPart part, String rootName, AnimationCurve.CurveFormat format,
                                        CapturedEntity capture, int tick, boolean recursive) {
        Vector3f pos = getPosition(part, new Vector3f());
        Quaternionf rot = format.hasRotation() ? getRotation(part, new Quaternionf()) : null;
        Vector3f scale = null;
        if (format.hasScale()) {
            scale = part.visible ? getScale(part, new Vector3f()) : new Vector3f(ZERO_SCALE);
        }

        capture.addFrame(rootName, tick, format, pos, rot, scale);

        if (recursive) {
            for (var childEntry : getChildren(part).entrySet()) {
                String childPath = rootName + "/" + childEntry.getKey();
                captureModelPose(childEntry.getValue(), childPath, format, capture, tick, true);
            }
        }
    }

    /**
     * Decompose an affine transformation matrix {@code M = T * R * S} accurately even when
     * {@code M} has non-unit scale (e.g. baby mobs, slimes, attribute scale) or a reflection
     * (negative 3x3 determinant).
     */
    public static void decomposeTransform(Matrix4fc transform, Vector3f posOut, Quaternionf rotOut, Vector3f scaleOut) {
        transform.getTranslation(posOut);

        Vector3f col0 = new Vector3f(transform.m00(), transform.m01(), transform.m02());
        Vector3f col1 = new Vector3f(transform.m10(), transform.m11(), transform.m12());
        Vector3f col2 = new Vector3f(transform.m20(), transform.m21(), transform.m22());

        float sx = col0.length();
        float sy = col1.length();
        float sz = col2.length();

        float det = transform.determinant3x3();
        if (det < 0f) {
            sx = -sx;
        }
        scaleOut.set(sx, sy, sz);

        if (Math.abs(sx) < 1e-6f || Math.abs(sy) < 1e-6f || Math.abs(sz) < 1e-6f) {
            rotOut.identity();
            return;
        }

        col0.div(sx);
        col1.div(sy);
        col2.div(sz);

        Matrix3f rotMat = new Matrix3f(
                col0.x, col0.y, col0.z,
                col1.x, col1.y, col1.z,
                col2.x, col2.y, col2.z
        );
        rotOut.setFromNormalized(rotMat).normalize();
    }

    /**
     * Identify all parent-child relations in this part's children.
     *
     * @param part             Root part to scan.
     * @param rootName         Name of the root part.
     * @param relationConsumer A consumer that accepts a child part and its parent.
     */
    public static void buildParentHierarchy(ModelPart part, String rootName, BiConsumer<String, String> relationConsumer) {
        for (var childEntry : getChildren(part).entrySet()) {
            String childPath = rootName + "/" + childEntry.getKey();
            relationConsumer.accept(childPath, rootName);
            buildParentHierarchy(childEntry.getValue(), childPath, relationConsumer);
        }
    }

    /**
     * Iterate over a model part and all its children.
     *
     * @param part         Root part.
     * @param rootName     Name of the root part.
     * @param partConsumer A consumer that accepts child part path and object.
     * @apiNote The parent part <em>is</em> included in the enumeration.
     */
    public static void forEachPart(ModelPart part, String rootName, BiConsumer<String, ModelPart> partConsumer) {
        forEachPart(part, rootName, partConsumer, p -> true);
    }

    /**
     * Iterate over a model part and all its children.
     *
     * @param part         Root part.
     * @param rootName     Name of the root part.
     * @param partConsumer A consumer that accepts child part path and object.
     * @param predicate    A predicate to test whether iteration should continue over a given part.
     *                     The first part to return false will have itself and its children excluded from iteration.
     * @apiNote The parent part <em>is</em> included in the enumeration.
     */
    public static void forEachPart(ModelPart part, String rootName, BiConsumer<String, ModelPart> partConsumer, Predicate<ModelPart> predicate) {
        if (!predicate.test(part))
            return;

        partConsumer.accept(rootName, part);
        for (var childEntry : getChildren(part).entrySet()) {
            String childPath = rootName + "/" + childEntry.getKey();
            forEachPart(childEntry.getValue(), childPath, partConsumer, predicate);
        }
    }

    public static Vector3f getPosition(ModelPart part, Vector3f dest) {
        return dest.set(part.x / 16f, part.y / 16f, part.z / 16f);
    }

    public static Quaternionf getRotation(ModelPart part, Quaternionf dest) {
        return dest.rotationZYX(part.zRot, part.yRot, part.xRot);
    }

    public static Vector3f getScale(ModelPart part, Vector3f dest) {
        return dest.set(part.xScale, part.yScale, part.zScale);
    }

    /**
     * Render a model part into an OBJ mesh.
     *
     * @param modelPart  Model part to render.
     * @param targetMesh Mesh to render into.
     * @return <code>targetMesh</code>
     */
    public static Obj modelPartToMesh(ModelPart modelPart, Obj targetMesh) {
        if (modelPart.skipDraw) {
            return targetMesh;
        }
        ObjVertexConsumer vertexConsumer = new ObjVertexConsumer(targetMesh);
        vertexConsumer.setEnableColors(false);
        vertexConsumer.setEnableNormals(false);

        for (var cuboid : getCuboids(modelPart)) {
            cuboid.compile(MeshUtils.IDENTITY_ENTRY, vertexConsumer, 255, 0, Integer.MAX_VALUE);
        }
        vertexConsumer.pushFace();
        return targetMesh;
    }

    // Shortcut methods to reduce typing
    private static Map<String, ModelPart> getChildren(ModelPart part) {
        return ((AccessorModelPart)(Object) part).getChildren();
    }

    private static List<ModelPart.Cube> getCuboids(ModelPart part) {
        return ((AccessorModelPart)(Object) part).getCubes();
    }
}

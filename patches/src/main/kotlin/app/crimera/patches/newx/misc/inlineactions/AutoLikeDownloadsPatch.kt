package app.crimera.patches.newx.misc.inlineactions

import app.crimera.bytecode.insertHook
import app.crimera.bytecode.methodReference
import app.crimera.patches.common.requireExactlyOne
import app.crimera.patches.common.scopedMatchAll
import app.crimera.patches.newx.models.readModelAccessor
import app.crimera.patches.newx.models.resolveFieldAccessor
import app.crimera.patches.newx.models.resolvedNewXInlineActionBarModels
import app.crimera.patches.newx.models.resolvedNewXInlineActionModels
import app.crimera.patches.newx.models.resolvedNewXPostModels
import app.crimera.patches.newx.settings.Categories
import app.crimera.patches.newx.settings.Groups
import app.crimera.patches.newx.settings.newXSettings
import app.crimera.patches.newx.utils.Constants.COMPATIBILITY_NEW_X
import app.crimera.patches.newx.utils.unsupportedOnMount
import app.crimera.patches.settings.customScreen
import app.crimera.patches.settings.group
import app.crimera.patches.settings.settingStrings
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.StringComparisonType
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.methodCall
import app.morphe.patcher.opcode
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.classDefByOrNull
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.string
import app.morphe.patcher.util.getReference
import app.morphe.patcher.util.p0Register
import app.morphe.patcher.util.proxy.mutableTypes.MutableClass
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.util.cloneMutable
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference

private const val EXTENSION = "Lapp/morphe/extension/newx/misc/AutoLikeDownloads;"
private const val OBJECT_DESCRIPTOR = "Ljava/lang/Object;"
private const val LONG_DESCRIPTOR = "Ljava/lang/Long;"
private const val LIKE_ACTION = "LIKE"

// Kotlin default-argument mask of the post-action call: default extras (8), no post id (16).
private const val LIKE_DEFAULTS_MASK = 8 or 16

/** The account storage keys the extension reads the current user and the account list with. */
private object AccountStorageKeysFingerprint : Fingerprint(
    definingClass = "Lcom/x/",
    name = "toString",
    filters = listOf(
        string(
            "AccountStorageKeys(currentUserIdKey=current_user_id, userIdKey=account_user_id, " +
                "userNameKey=com.twitter.android.username,",
            StringComparisonType.STARTS_WITH,
        ),
    ),
)

/** Draws a like button: picks the like animation, reads its "animating" state, renders both. */
private object LikeButtonFingerprint : Fingerprint(
    name = "invoke",
    returnType = OBJECT_DESCRIPTOR,
    parameters = listOf(OBJECT_DESCRIPTOR, OBJECT_DESCRIPTOR),
    filters = listOf(
        methodCall(
            parameters = listOf("I", LONG_DESCRIPTOR, "Ljava/lang/String;", "Z"),
            returnType = "Lcom/x/lottie/",
        ),
        methodCall(definingClass = "Landroidx/compose/runtime/", name = "getValue"),
        opcode(Opcode.INVOKE_STATIC_RANGE),
    ),
)

@Suppress("unused")
val newXAutoLikeDownloadsPatch =
    patch(
        name = "NewX: Auto-like downloaded posts",
        description = "Likes a post when you download its media, with the inline download button " +
            "or with NewX's own download buttons.",
        default = false,
    ) {
        unsupportedOnMount(default = false)
        compatibleWith(COMPATIBILITY_NEW_X)
        category("NewX patches")
        // The redirect patch owns the hooks on NewX's own download buttons.
        dependsOn(newXInlineDownloadButtonPatch, newXNativeDownloadRedirectPatch)

        newXSettings {
            category(Categories.POST_ACTIONS_MEDIA) {
                group(Groups.INLINE_DOWNLOAD) {
                    customScreen(
                        id = "newx.content.inline_download.auto_like_accounts",
                        strings = settingStrings(
                            "piko_newx_inline_download_auto_like_accounts_title",
                            summary = "piko_newx_inline_download_auto_like_accounts_summary",
                        ),
                        order = 175,
                        fragmentClassDescriptor =
                            "Lapp/morphe/extension/newx/misc/AutoLikeAccountsFragment;",
                    )
                }
            }
        }

        execute {
            val entryModels = resolvedNewXInlineActionModels()
            val barModels = resolvedNewXInlineActionBarModels()
            val postModels = resolvedNewXPostModels()

            // The inline action bar presenter holds the post-actions repository, the class that
            // registers the durable "LIKE" action in its constructor.
            val presenterClass = mutableClassDefBy(barModels.inlineActionBarDescriptor)
            val repositoryField = requireExactlyOne(
                "NewX inline presenter post-actions repository",
                presenterClass.fields.filter { field ->
                    !AccessFlags.STATIC.isSet(field.accessFlags) &&
                        classDefByOrNull(field.type)?.methods?.any { method ->
                            method.name == "<init>" && method.implementation?.instructions?.any {
                                it.getReference<StringReference>()?.string == LIKE_ACTION
                            } == true
                        } == true
                },
            )
            val repositoryType = repositoryField.type
            // Its only com.x.models value wrapping a long is the UserIdentifier of its account.
            val (userField, userIdField) = requireExactlyOne(
                "NewX post-actions repository account id",
                classDefByOrNull(repositoryType)!!.fields.mapNotNull { field ->
                    if (AccessFlags.STATIC.isSet(field.accessFlags) || !field.type.startsWith("Lcom/x/models/")) {
                        return@mapNotNull null
                    }
                    val id = classDefByOrNull(field.type)?.fields?.singleOrNull {
                        !AccessFlags.STATIC.isSet(it.accessFlags) && it.type == "J"
                    }
                    id?.let { field to it }
                },
            )
            listOf(userField, userIdField).forEach {
                if (!AccessFlags.PUBLIC.isSet(it.accessFlags)) {
                    throw PatchException("NewX account id field is not public: $it")
                }
            }
            requireExactlyOne("NewX account storage keys", AccountStorageKeysFingerprint.scopedMatchAll())
            // Its static (repository, post, action, durable action, extras, post id, mask) call is
            // what the like button queues.
            val likeMethod = requireExactlyOne(
                "NewX post-action call in $repositoryType",
                classDefByOrNull(repositoryType)!!.methods.filter { method ->
                    val parameters = method.parameterTypes.map(CharSequence::toString)
                    AccessFlags.STATIC.isSet(method.accessFlags) && method.returnType == "V" &&
                        parameters == listOf(
                            repositoryType,
                            postModels.contextualPostDescriptor,
                            entryModels.postActionTypeDescriptor,
                            "Ljava/lang/String;",
                            "Ljava/util/Map;",
                            parameters.getOrNull(5),
                            "I",
                        ) && parameters.getOrNull(5)?.startsWith("L") == true
                },
            )
            val favoriteField = requireExactlyOne(
                "NewX Favorite post action",
                mutableClassDefBy(entryModels.postActionTypeDescriptor).fields.filter {
                    it.name == "Favorite" && AccessFlags.STATIC.isSet(it.accessFlags)
                },
            )

            val extensionClass = mutableClassDefBy(EXTENSION)
            extensionClass.bridge("patched").insertHook(0, relocateBranchTargets = false) {
                constInt(0, 1)
                returnValue(0)
            }
            extensionClass.portFieldRead(
                "getPostActionRepository",
                presenterClass,
                repositoryField,
            )
            extensionClass.portFieldRead(
                "getInlineActionEntries",
                mutableClassDefBy(postModels.canonicalPostDescriptor),
                barModels.canonicalPostInlineActionEntryField,
            )

            extensionClass.spareRegisterBridge("getAccountId", 2).let { helper ->
                helper.insertHook(0, relocateBranchTargets = false) {
                    move(0, helper.p0Register, OBJECT_DESCRIPTOR)
                    checkCast(0, repositoryType)
                    iget(0, 0, userField)
                    iget(0, 0, userIdField)
                    returnWide(0)
                }
            }

            val likeBridge = extensionClass.spareRegisterBridge("likePost", 7)
            likeBridge.insertHook(0, relocateBranchTargets = false) {
                val repository = likeBridge.p0Register
                move(0, repository, OBJECT_DESCRIPTOR)
                checkCast(0, repositoryType)
                move(1, repository + 1, OBJECT_DESCRIPTOR)
                checkCast(1, postModels.contextualPostDescriptor)
                sget(2, favoriteField)
                constString(3, LIKE_ACTION)
                constInt(4, 0)
                constInt(5, 0)
                constInt(6, LIKE_DEFAULTS_MASK)
                add(BuilderInstruction3rc(Opcode.INVOKE_STATIC_RANGE, 0, 7, likeMethod))
                returnVoid()
            }

            hookLikeButton(extensionClass)
        }
    }

private fun hookLikeButton(extensionClass: MutableClass) {
    // Sports plays render the same way, but box their like count right before picking the animation.
    val match = requireExactlyOne(
        "NewX like button",
        LikeButtonFingerprint.scopedMatchAll().filter { match ->
            match.originalMethod.implementation!!.instructions
                .take(match.instructionMatches.first().index).takeLast(8)
                .none { it.getReference<MethodReference>()?.definingClass == LONG_DESCRIPTOR }
        },
    )
    val button = match.method
    val code = button.instructions.toList()
    val stateRead = match.instructionMatches[1].index
    val stateRegister = (code[stateRead] as FiveRegisterInstruction).registerC
    val stateType = requireNotNull(
        code.take(stateRead).lastOrNull {
            it.opcode == Opcode.IGET_OBJECT && (it as TwoRegisterInstruction).registerA == stateRegister
        }?.getReference<FieldReference>()?.type,
    ) { "NewX like button animation state is not a field: $button" }
    val setValue = requireExactlyOne(
        "NewX Compose state setter",
        classDefByOrNull(stateType)!!.methods.filter {
            it.name == "setValue" && it.parameterTypes == listOf(OBJECT_DESCRIPTOR)
        },
    )
    // The renderer's first argument is the liked flag, read from a field before the state.
    val renderer = code.withIndex().drop(stateRead).first { (_, instruction) ->
        instruction.opcode == Opcode.INVOKE_STATIC_RANGE &&
            instruction.getReference<MethodReference>()!!.parameterTypes.let {
                it.size > 2 && it[0] == "Z" && it[1].startsWith("Lcom/x/lottie/") && it[2] == "Z"
            }
    }.value as RegisterRangeInstruction
    val likedRegister = renderer.startRegister
    if (code.take(stateRead).none {
            it.opcode == Opcode.IGET_BOOLEAN && (it as TwoRegisterInstruction).registerA == likedRegister
        }
    ) {
        throw PatchException("NewX like button liked flag is not read before its animation state: $button")
    }

    button.insertHook(stateRead, relocateBranchTargets = true) {
        invokeStatic(methodReference("$EXTENSION->onLikeButton(Ljava/lang/Object;Z)V"), stateRegister, likedRegister)
    }
    val setState = extensionClass.bridge("setState")
    setState.insertHook(0, relocateBranchTargets = false) {
        val state = setState.p0Register
        checkCast(state, stateType)
        invokeInterface(setValue, state, state + 1)
        returnVoid()
    }
}

private fun MutableClass.bridge(name: String): MutableMethod =
    requireExactlyOne("NewX auto-like bridge $name", methods.filter { it.name == name })

/** Replaces the bridge with a copy that has [registers] extra local registers. */
private fun MutableClass.spareRegisterBridge(name: String, registers: Int): MutableMethod {
    val stub = bridge(name)
    return stub.cloneMutable(additionalRegisters = registers).also {
        methods.remove(stub)
        methods.add(it)
    }
}

/** Fills an `(Object)Object` bridge with a read of [field] from its cast argument. */
private fun MutableClass.portFieldRead(name: String, owner: MutableClass, field: FieldReference) {
    val accessor = owner.resolveFieldAccessor(field, "auto-like $name")
    val helper = bridge(name)
    helper.insertHook(0, relocateBranchTargets = false) {
        val value = helper.p0Register
        checkCast(value, owner.type)
        readModelAccessor(accessor, value)
        returnObject(value)
    }
}

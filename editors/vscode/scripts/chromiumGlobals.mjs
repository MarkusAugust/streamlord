/** The globals of a page in Chromium 148 that TypeScript's libraries do not declare: navigation, scheduler, Temporal and the like. */
export const CHROMIUM_GLOBALS = (
  "AbsoluteOrientationSensor Accelerometer AnimationTrigger AudioPlaybackStats AudioSinkInfo " +
  "BackgroundFetchManager BackgroundFetchRecord BackgroundFetchRegistration BarcodeDetector BatteryManager " +
  "BeforeInstallPromptEvent Bluetooth BluetoothCharacteristicProperties BluetoothDevice " +
  "BluetoothRemoteGATTCharacteristic BluetoothRemoteGATTDescriptor BluetoothRemoteGATTServer " +
  "BluetoothRemoteGATTService BluetoothUUID BrowserCaptureMediaStreamTrack CSSFunctionDeclarations " +
  "CSSFunctionDescriptors CSSFunctionRule CSSMarginRule CSSPositionTryDescriptors CSSPositionTryRule " +
  "CSSPositionValue CaptureController ChapterInformation CharacterBoundsUpdateEvent ClipboardChangeEvent " +
  "CloseWatcher CommandEvent CrashReportContext CreateMonitor CropTarget DOMError DelegatedInkTrailPresenter " +
  "DeviceMotionEventAcceleration DeviceMotionEventRotationRate DevicePosture DigitalCredential " +
  "DocumentPictureInPicture DocumentPictureInPictureEvent EditContext EyeDropper FeaturePolicy " +
  "FederatedCredential Fence FencedFrameConfig FetchLaterResult FileSystemObserver FontData GPU GPUAdapter " +
  "GPUAdapterInfo GPUBindGroup GPUBindGroupLayout GPUBuffer GPUBufferUsage GPUCanvasContext GPUColorWrite " +
  "GPUCommandBuffer GPUCommandEncoder GPUCompilationInfo GPUCompilationMessage GPUComputePassEncoder " +
  "GPUComputePipeline GPUDevice GPUDeviceLostInfo GPUError GPUExternalTexture GPUInternalError GPUMapMode " +
  "GPUOutOfMemoryError GPUPipelineError GPUPipelineLayout GPUQuerySet GPUQueue GPURenderBundle " +
  "GPURenderBundleEncoder GPURenderPassEncoder GPURenderPipeline GPUSampler GPUShaderModule GPUShaderStage " +
  "GPUSupportedFeatures GPUSupportedLimits GPUTexture GPUTextureUsage GPUTextureView GPUUncapturedErrorEvent " +
  "GPUValidationError GravitySensor Gyroscope HID HIDConnectionEvent HIDDevice HIDInputReportEvent " +
  "HTMLFencedFrameElement HTMLGeolocationElement HTMLSelectedContentElement IDBRecord IdentityCredential " +
  "IdentityCredentialError IdentityProvider IdleDetector Ink InputDeviceCapabilities IntegrityViolationReportBody " +
  "InterestEvent Iterator Keyboard KeyboardLayoutMap LanguageDetector LanguageModel LaunchParams LaunchQueue " +
  "LayoutShift LayoutShiftAttribution LinearAccelerationSensor MediaStreamEvent MediaStreamTrackAudioStats " +
  "MediaStreamTrackGenerator MediaStreamTrackProcessor MediaStreamTrackVideoStats NavigateEvent Navigation " +
  "NavigationCurrentEntryChangeEvent NavigationDestination NavigationPrecommitController NavigationTransition " +
  "NavigatorManagedData NavigatorUAData NetworkInformation NotRestoredReasonDetails NotRestoredReasons " +
  "OTPCredential Observable OrientationSensor Origin PERSISTENT PasswordCredential PaymentManager " +
  "PerformanceElementTiming PerformanceLongAnimationFrameTiming PerformanceLongTaskTiming PerformanceScriptTiming " +
  "PerformanceTimingConfidence PeriodicSyncManager Presentation PresentationAvailability PresentationConnection " +
  "PresentationConnectionAvailableEvent PresentationConnectionCloseEvent PresentationConnectionList " +
  "PresentationReceiver PresentationRequest PressureObserver PressureRecord Profiler ProtectedAudience " +
  "QuotaExceededError RelativeOrientationSensor RestrictionTarget Sanitizer Scheduler Scheduling ScreenDetailed " +
  "ScreenDetails ScrollTimeline Sensor SensorErrorEvent Serial SerialPort SharedStorage SharedStorageAppendMethod " +
  "SharedStorageClearMethod SharedStorageDeleteMethod SharedStorageModifierMethod SharedStorageSetMethod " +
  "SharedStorageWorklet SnapEvent SpeechGrammar SpeechGrammarList SpeechRecognition SpeechRecognitionErrorEvent " +
  "SpeechRecognitionEvent SpeechRecognitionPhrase StorageBucket StorageBucketManager Subscriber Summarizer " +
  "SyncManager TEMPORARY TaskAttributionTiming TaskController TaskPriorityChangeEvent TaskSignal Temporal " +
  "TextFormat TextFormatUpdateEvent TextUpdateEvent TimelineTrigger TimelineTriggerRange TimelineTriggerRangeList " +
  "Translator TrustedHTML TrustedScript TrustedScriptURL TrustedTypePolicy TrustedTypePolicyFactory URLPattern " +
  "USB USBAlternateInterface USBConfiguration USBConnectionEvent USBDevice USBEndpoint USBInTransferResult " +
  "USBInterface USBIsochronousInTransferPacket USBIsochronousInTransferResult USBIsochronousOutTransferPacket " +
  "USBIsochronousOutTransferResult USBOutTransferResult ViewTimeline Viewport VirtualKeyboard " +
  "VirtualKeyboardGeometryChangeEvent VisibilityStateEntry WGSLLanguageFeatures WebGLObject " +
  "WebKitMutationObserver WebSocketError WebSocketStream WindowControlsOverlay " +
  "WindowControlsOverlayGeometryChangeEvent XRAnchor XRAnchorSet XRBoundedReferenceSpace XRCPUDepthInformation " +
  "XRCamera XRCompositionLayer XRCubeLayer XRCylinderLayer XRDOMOverlayState XRDepthInformation XREquirectLayer " +
  "XRFrame XRHand XRHitTestResult XRHitTestSource XRInputSource XRInputSourceArray XRInputSourceEvent " +
  "XRInputSourcesChangeEvent XRJointPose XRJointSpace XRLayer XRLayerEvent XRLightEstimate XRLightProbe XRPlane " +
  "XRPlaneSet XRPose XRProjectionLayer XRQuadLayer XRRay XRReferenceSpace XRReferenceSpaceEvent XRRenderState " +
  "XRRigidTransform XRSession XRSessionEvent XRSpace XRSubImage XRSystem XRTransientInputHitTestResult " +
  "XRTransientInputHitTestSource XRView XRViewerPose XRViewport XRVisibilityMaskChangeEvent XRWebGLBinding " +
  "XRWebGLDepthInformation XRWebGLLayer XRWebGLSubImage crashReport credentialless documentPictureInPicture fence " +
  "fetchLater find getScreenDetails launchQueue navigation offscreenBuffering onappinstalled " +
  "onbeforeinstallprompt onbeforexrselect oncommand oncontentvisibilityautostatechange onmousewheel " +
  "onscrollsnapchange onscrollsnapchanging onsearch queryLocalFonts scheduler sharedStorage showDirectoryPicker " +
  "showOpenFilePicker showSaveFilePicker styleMedia trustedTypes viewport webkitCancelAnimationFrame " +
  "webkitMediaStream webkitRTCPeerConnection webkitRequestAnimationFrame webkitRequestFileSystem " +
  "webkitResolveLocalFileSystemURL webkitSpeechGrammar webkitSpeechGrammarList webkitSpeechRecognition " +
  "webkitSpeechRecognitionError webkitSpeechRecognitionEvent when "
)
  .trim()
  .split(" ");
